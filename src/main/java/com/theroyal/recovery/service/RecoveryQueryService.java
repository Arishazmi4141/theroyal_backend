package com.theroyal.recovery.service;

import com.theroyal.accounting.dto.CashOrBank;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.text.Texts;
import com.theroyal.loan.calculation.Amounts;
import com.theroyal.recovery.dto.RecoveryResponse;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Recovery receipts: one, a loan's, or a filtered list (admin only). */
@Service
public class RecoveryQueryService {

  /** List filters; all optional. {@code q} searches receipt, loan number and customer. */
  public record Filter(LocalDate from, LocalDate to, String status, String q) {}

  /** API sort name → SQL column. */
  public static final Map<String, String> SORTS =
      Map.of("date", "r.recovery_date", "amount", "r.amount", "createdAt", "r.created_at");

  private static final String FROM =
      """
        FROM loan_recoveries r
        JOIN loan_accounts l ON l.id = r.loan_id
        JOIN customers c ON c.id = r.customer_id
        JOIN ledger_accounts a ON a.id = r.cash_account_id
        JOIN users cu ON cu.id = r.created_by
        LEFT JOIN users ru ON ru.id = r.reversed_by
      """;

  private static final String SELECT =
      """
      SELECT r.public_id, r.receipt_number, r.status, r.recovery_date, r.created_at, r.amount,
             r.method, a.code AS account_code, r.reference_no, r.notes, r.backdate_reason,
             l.loan_number, l.loan_type, c.public_id AS customer_id, c.customer_ref,
             c.full_name AS customer_name, cu.full_name AS recorded_by,
             (SELECT j.journal_no FROM ledger_journals j
               WHERE j.recovery_id = r.id AND j.reversal_of_journal_id IS NULL) AS journal_no,
             (SELECT j.journal_no FROM ledger_journals j
               WHERE j.recovery_id = r.id AND j.reversal_of_journal_id IS NOT NULL)
                 AS reversal_journal_no,
             r.reversal_reason, r.reversed_at, ru.full_name AS reversed_by_name
      """
          + FROM;

  private final NamedParameterJdbcTemplate jdbc;

  public RecoveryQueryService(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(readOnly = true)
  public RecoveryResponse get(String receiptNumber) {
    return jdbc
        .query(
            SELECT + " WHERE r.receipt_number = :no",
            new MapSqlParameterSource("no", receiptNumber),
            RecoveryQueryService::recovery)
        .stream()
        .findFirst()
        .orElseThrow(() -> new NotFoundException("Recovery"));
  }

  /** A loan's recoveries, newest first. */
  @Transactional(readOnly = true)
  public List<RecoveryResponse> ofLoan(long loanId) {
    return jdbc.query(
        SELECT + " WHERE r.loan_id = :loan ORDER BY r.recovery_date DESC, r.id DESC",
        new MapSqlParameterSource("loan", loanId),
        RecoveryQueryService::recovery);
  }

  /** Σ posted recoveries of a loan. */
  @Transactional(readOnly = true)
  public BigDecimal recovered(long loanId) {
    BigDecimal v =
        jdbc.queryForObject(
            "SELECT coalesce(sum(amount), 0) FROM loan_recoveries"
                + " WHERE loan_id = :loan AND status = 'POSTED'",
            new MapSqlParameterSource("loan", loanId),
            BigDecimal.class);
    return money(v);
  }

  @Transactional(readOnly = true)
  public Page<RecoveryResponse> list(Filter f, Pageable pageable) {
    StringBuilder where = new StringBuilder(" WHERE true");
    MapSqlParameterSource p = new MapSqlParameterSource();
    if (f.from() != null) {
      where.append(" AND r.recovery_date >= :from");
      p.addValue("from", f.from());
    }
    if (f.to() != null) {
      where.append(" AND r.recovery_date <= :to");
      p.addValue("to", f.to());
    }
    if (f.status() != null) {
      where.append(" AND r.status = :status");
      p.addValue("status", f.status());
    }
    String q = Texts.clean(f.q());
    if (q != null) {
      where.append(
          " AND (r.receipt_number ILIKE :q OR l.loan_number ILIKE :q OR c.full_name ILIKE :q"
              + " OR c.customer_ref ILIKE :q)");
      p.addValue("q", Texts.likeContains(q));
    }
    Long total = jdbc.queryForObject("SELECT count(*)" + FROM + where, p, Long.class);
    p.addValue("limit", pageable.getPageSize());
    p.addValue("offset", pageable.getOffset());
    List<RecoveryResponse> rows =
        jdbc.query(
            SELECT + where + orderBy(pageable) + " LIMIT :limit OFFSET :offset",
            p,
            RecoveryQueryService::recovery);
    return new PageImpl<>(rows, pageable, total == null ? 0 : total);
  }

  static String orderBy(Pageable pageable) {
    if (pageable.getSort().isUnsorted()) {
      return " ORDER BY r.recovery_date DESC, r.id DESC";
    }
    return " ORDER BY "
        + pageable.getSort().stream()
            .map(o -> o.getProperty() + (o.isAscending() ? " ASC" : " DESC"))
            .collect(Collectors.joining(", "))
        + ", r.id DESC";
  }

  private static RecoveryResponse recovery(ResultSet rs, int row) throws SQLException {
    String backdateReason = rs.getString("backdate_reason");
    RecoveryResponse.Reversal reversal =
        "REVERSED".equals(rs.getString("status"))
            ? new RecoveryResponse.Reversal(
                instant(rs, "reversed_at"),
                rs.getString("reversal_reason"),
                rs.getString("reversed_by_name"),
                rs.getString("reversal_journal_no"))
            : null;
    return new RecoveryResponse(
        rs.getObject("public_id", java.util.UUID.class),
        rs.getString("receipt_number"),
        rs.getString("status"),
        rs.getObject("recovery_date", LocalDate.class),
        instant(rs, "created_at"),
        money(rs.getBigDecimal("amount")),
        rs.getString("method"),
        CashOrBank.ofAccountCode(rs.getString("account_code")),
        rs.getString("reference_no"),
        rs.getString("notes"),
        backdateReason != null,
        backdateReason,
        rs.getString("loan_number"),
        rs.getString("loan_type"),
        rs.getObject("customer_id", java.util.UUID.class),
        rs.getString("customer_ref"),
        rs.getString("customer_name"),
        rs.getString("recorded_by"),
        rs.getString("journal_no"),
        reversal);
  }

  private static BigDecimal money(BigDecimal value) {
    return value == null ? Amounts.ZERO : value.setScale(2);
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp t = rs.getTimestamp(column);
    return t == null ? null : t.toInstant();
  }
}
