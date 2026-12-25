package com.theroyal.collection.repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Append-only rows that belong to a payment: its allocations and its reversal. Written with JDBC
 * (batch inserts, no entity life cycle); the database checks them against the payment at commit.
 */
@Repository
public class PaymentRecords {

  /** One allocation, with the installment it settled. */
  public record AllocationRow(
      long paymentId,
      long installmentId,
      int seq,
      int versionNo,
      LocalDate dueDate,
      BigDecimal amount) {}

  /** The reversal of a payment. */
  public record ReversalRow(
      long paymentId,
      String reason,
      BigDecimal principalDelta,
      BigDecimal interestDelta,
      long journalId,
      Long requestId,
      long reversedBy,
      Instant reversedAt) {}

  private final JdbcTemplate jdbc;
  private final NamedParameterJdbcTemplate named;

  public PaymentRecords(JdbcTemplate jdbc, NamedParameterJdbcTemplate named) {
    this.jdbc = jdbc;
    this.named = named;
  }

  /** {@code amounts}: installment id → amount, in allocation order. */
  public void insertAllocations(long paymentId, Map<Long, BigDecimal> amounts) {
    List<Object[]> rows = new ArrayList<>();
    amounts.forEach(
        (installmentId, amount) -> rows.add(new Object[] {paymentId, installmentId, amount}));
    jdbc.batchUpdate(
        "INSERT INTO payment_allocations (payment_id, installment_id, amount) VALUES (?, ?, ?)",
        rows);
  }

  /** Allocations of the given payments, oldest installment first. */
  public Map<Long, List<AllocationRow>> allocationsOf(Collection<Long> paymentIds) {
    Map<Long, List<AllocationRow>> byPayment = new HashMap<>();
    if (paymentIds.isEmpty()) {
      return byPayment;
    }
    named.query(
        """
        SELECT a.payment_id, a.installment_id, i.seq, v.version_no, i.due_date, a.amount
        FROM payment_allocations a
                 JOIN loan_installments i ON i.id = a.installment_id
                 JOIN loan_schedule_versions v ON v.id = i.schedule_version_id
        WHERE a.payment_id IN (:ids)
        ORDER BY i.due_date, i.seq, a.id
        """,
        new MapSqlParameterSource("ids", paymentIds),
        rs -> {
          long paymentId = rs.getLong(1);
          byPayment
              .computeIfAbsent(paymentId, k -> new ArrayList<>())
              .add(
                  new AllocationRow(
                      paymentId,
                      rs.getLong(2),
                      rs.getInt(3),
                      rs.getInt(4),
                      rs.getObject(5, LocalDate.class),
                      rs.getBigDecimal(6)));
        });
    return byPayment;
  }

  public void insertReversal(ReversalRow r) {
    jdbc.update(
        """
        INSERT INTO payment_reversals (payment_id, reason, principal_delta, interest_delta,
                                       journal_id, request_id, reversed_by, reversed_at)
        VALUES (?, ?, ?, ?, ?, ?, ?, ?)
        """,
        r.paymentId(),
        r.reason(),
        r.principalDelta(),
        r.interestDelta(),
        r.journalId(),
        r.requestId(),
        r.reversedBy(),
        Timestamp.from(r.reversedAt()));
  }

  public Map<Long, ReversalRow> reversalsOf(Collection<Long> paymentIds) {
    Map<Long, ReversalRow> byPayment = new HashMap<>();
    if (paymentIds.isEmpty()) {
      return byPayment;
    }
    named.query(
        """
        SELECT payment_id, reason, principal_delta, interest_delta, journal_id, request_id,
               reversed_by, reversed_at
        FROM payment_reversals WHERE payment_id IN (:ids)
        """,
        new MapSqlParameterSource("ids", paymentIds),
        rs -> {
          Long requestId = rs.getObject(6, Long.class);
          byPayment.put(
              rs.getLong(1),
              new ReversalRow(
                  rs.getLong(1),
                  rs.getString(2),
                  rs.getBigDecimal(3),
                  rs.getBigDecimal(4),
                  rs.getLong(5),
                  requestId,
                  rs.getLong(7),
                  rs.getTimestamp(8).toInstant()));
        });
    return byPayment;
  }

  /** Id of the COLLECTION journal of a payment. */
  /**
   * Whether the payment paid towards an installment that a top-up has since replaced. Releasing it
   * would leave money owed on no installment, so such a payment cannot be reversed.
   */
  public boolean touchesSupersededInstallment(long paymentId) {
    Boolean found =
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM payment_allocations a"
                + " JOIN loan_installments i ON i.id = a.installment_id"
                + " WHERE a.payment_id = ? AND i.superseded_by_version_id IS NOT NULL)",
            Boolean.class,
            paymentId);
    return Boolean.TRUE.equals(found);
  }

  /** Whether a collector's reversal request on one of the loan's receipts awaits a decision. */
  public boolean hasPendingReversalRequest(long loanId) {
    Boolean found =
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM reversal_requests r JOIN payments p ON p.id = r.payment_id"
                + " WHERE p.loan_id = ? AND r.status = 'PENDING')",
            Boolean.class,
            loanId);
    return Boolean.TRUE.equals(found);
  }

  /** Receipt numbers by payment id. */
  public Map<Long, String> receiptNumbers(Collection<Long> paymentIds) {
    Map<Long, String> out = new HashMap<>();
    if (paymentIds.isEmpty()) {
      return out;
    }
    named.query(
        "SELECT id, receipt_number FROM payments WHERE id IN (:ids)",
        new MapSqlParameterSource("ids", paymentIds),
        rs -> {
          out.put(rs.getLong(1), rs.getString(2));
        });
    return out;
  }

  /** Interest portion by payment id (the interest a renewal credit realised). */
  public Map<Long, BigDecimal> interestPortions(Collection<Long> paymentIds) {
    Map<Long, BigDecimal> out = new HashMap<>();
    if (paymentIds.isEmpty()) {
      return out;
    }
    named.query(
        "SELECT id, interest_portion FROM payments WHERE id IN (:ids)",
        new MapSqlParameterSource("ids", paymentIds),
        rs -> {
          out.put(rs.getLong(1), rs.getBigDecimal(2));
        });
    return out;
  }

  public Optional<Long> collectionJournalId(long paymentId) {
    return jdbc
        .query(
            "SELECT id FROM ledger_journals WHERE payment_id = ? AND txn_type = 'COLLECTION'",
            (rs, i) -> rs.getLong(1),
            paymentId)
        .stream()
        .findFirst();
  }

  /** User id → full name, for "collected by" and "decided by" labels. */
  public Map<Long, String> userNames(Collection<Long> userIds) {
    Map<Long, String> names = new HashMap<>();
    if (userIds.isEmpty()) {
      return names;
    }
    named.query(
        "SELECT id, full_name FROM users WHERE id IN (:ids)",
        new MapSqlParameterSource("ids", userIds),
        rs -> {
          names.put(rs.getLong(1), rs.getString(2));
        });
    return names;
  }
}
