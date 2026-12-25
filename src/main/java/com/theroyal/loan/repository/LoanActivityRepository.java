package com.theroyal.loan.repository;

import com.theroyal.loan.calculation.InstallmentSnapshot;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

/**
 * Money received on loans, read from the collections tables (V6) for the position and calendar
 * calculators. Only POSTED payments count: a reversed payment no longer settles anything.
 */
@Repository
public class LoanActivityRepository {

  private final NamedParameterJdbcTemplate jdbc;

  public LoanActivityRepository(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** Installment id → the parts paid towards it, in payment order. */
  public Map<Long, List<InstallmentSnapshot.Part>> partsByInstallment(Collection<Long> loanIds) {
    Map<Long, List<InstallmentSnapshot.Part>> parts = new HashMap<>();
    if (loanIds.isEmpty()) {
      return parts;
    }
    jdbc.query(
        """
        SELECT a.installment_id, p.payment_date, a.amount
        FROM payment_allocations a
                 JOIN payments p ON p.id = a.payment_id
        WHERE p.loan_id IN (:ids) AND p.status = 'POSTED'
        ORDER BY p.payment_date, p.id
        """,
        new MapSqlParameterSource("ids", loanIds),
        rs -> {
          parts
              .computeIfAbsent(rs.getLong(1), k -> new ArrayList<>())
              .add(
                  new InstallmentSnapshot.Part(
                      rs.getObject(2, LocalDate.class), rs.getBigDecimal(3)));
        });
    return parts;
  }

  /** Loan id → payment date → amount received that day. */
  public Map<Long, Map<LocalDate, BigDecimal>> receivedByDay(Collection<Long> loanIds) {
    Map<Long, Map<LocalDate, BigDecimal>> received = new HashMap<>();
    if (loanIds.isEmpty()) {
      return received;
    }
    jdbc.query(
        """
        SELECT loan_id, payment_date, sum(amount)
        FROM payments
        WHERE loan_id IN (:ids) AND status = 'POSTED'
        GROUP BY loan_id, payment_date
        """,
        new MapSqlParameterSource("ids", loanIds),
        rs -> {
          received
              .computeIfAbsent(rs.getLong(1), k -> new TreeMap<>())
              .put(rs.getObject(2, LocalDate.class), rs.getBigDecimal(3));
        });
    return received;
  }
}
