package com.theroyal.dashboard.service;

import com.theroyal.dashboard.dto.EmployeePerformance;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Collector performance (spec §15, Q-21 default): target = what fell due in the period on the daily
 * loans of the customers assigned to the collector <em>on each due date</em> (history kept, so a
 * reassignment moves future days only); collected = the collector's own receipts, net of reversals
 * posted in the period. Renewal settlements are not collections.
 */
@Service
public class PerformanceService {

  /**
   * Installments due in the period, per employee assigned on the due date. An assignment covers
   * {@code valid_from} up to the day before {@code valid_to} (a reassignment ends the old row and
   * starts the new one on the same day). An installment superseded before it fell due counts at
   * what was paid on it; one superseded after (an arrear folded into a reschedule) still counts on
   * its due date (D-113); days after a loan ended do not count.
   */
  private static final String DUE =
      """
      SELECT a.employee_id,
             sum(CASE WHEN i.superseded_by_version_id IS NULL OR i.due_date < sv.effective_date
                      THEN i.expected_amount - i.waived_amount
                      ELSE i.allocated_amount END) AS target
        FROM loan_installments i
        JOIN loan_accounts l ON l.id = i.loan_id
        LEFT JOIN loan_schedule_versions sv ON sv.id = i.superseded_by_version_id
        JOIN employee_customer_assignments a
          ON a.customer_id = l.customer_id
         AND a.valid_from <= i.due_date
         AND (a.valid_to IS NULL OR i.due_date < a.valid_to)
       WHERE l.loan_type = 'DAILY' AND l.status NOT IN ('DRAFT', 'CANCELLED')
         AND i.due_date BETWEEN :from AND :to {employee} AND {live}
       GROUP BY a.employee_id
      """
          .replace("{live}", LoanBook.DUE_WHILE_LIVE);

  /** Receipts dated in the period minus reversals posted in it, per collector (null = admin). */
  private static final String COLLECTED =
      """
      SELECT employee_id, sum(amount) AS amount, sum(receipts) AS receipts
        FROM (SELECT p.collector_employee_id AS employee_id, p.amount,
                     CASE WHEN p.status = 'POSTED' THEN 1 ELSE 0 END AS receipts
                FROM payments p
               WHERE p.method <> 'RENEWAL' AND p.payment_date BETWEEN :from AND :to
              UNION ALL
              SELECT p.collector_employee_id, -p.amount, 0
                FROM payment_reversals r
                JOIN payments p ON p.id = r.payment_id
                JOIN ledger_journals j ON j.id = r.journal_id
               WHERE p.method <> 'RENEWAL' AND j.txn_date BETWEEN :from AND :to) x
       GROUP BY employee_id
      """;

  private final NamedParameterJdbcTemplate jdbc;

  public PerformanceService(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** Every active employee, plus inactive ones with a target or collections in the period. */
  @Transactional(readOnly = true)
  public EmployeePerformance performance(LocalDate from, LocalDate to) {
    MapSqlParameterSource p = new MapSqlParameterSource("from", from).addValue("to", to);
    List<EmployeePerformance.Row> rows =
        jdbc.query(
            "WITH due AS ("
                + DUE.replace("{employee}", "")
                + "), coll AS ("
                + COLLECTED
                + ")"
                + """
                SELECT e.public_id, e.employee_code, e.full_name, e.status,
                       coalesce(due.target, 0) AS target,
                       coalesce(coll.amount, 0) AS collected,
                       coalesce(coll.receipts, 0) AS receipts,
                       (SELECT count(*) FROM employee_customer_assignments x
                         WHERE x.employee_id = e.id AND x.valid_to IS NULL) AS assigned,
                       (SELECT coalesce(sum(le.debit - le.credit), 0)
                          FROM ledger_entries le
                          JOIN ledger_accounts la ON la.id = le.account_id
                         WHERE la.employee_id = e.id) AS in_hand
                  FROM employees e
                  LEFT JOIN due ON due.employee_id = e.id
                  LEFT JOIN coll ON coll.employee_id = e.id
                 WHERE e.status = 'ACTIVE' OR due.employee_id IS NOT NULL
                    OR coll.employee_id IS NOT NULL
                 ORDER BY e.employee_code
                """,
            p,
            (rs, i) -> {
              BigDecimal target = LedgerFlows.money(rs.getBigDecimal("target"));
              BigDecimal collected = LedgerFlows.money(rs.getBigDecimal("collected"));
              return new EmployeePerformance.Row(
                  rs.getObject("public_id", UUID.class),
                  rs.getString("employee_code"),
                  rs.getString("full_name"),
                  rs.getString("status"),
                  target,
                  collected,
                  Periods.percent(collected, target),
                  rs.getInt("receipts"),
                  rs.getInt("assigned"),
                  LedgerFlows.money(rs.getBigDecimal("in_hand")));
            });
    BigDecimal[] office = {LedgerFlows.money(null)};
    int[] officeReceipts = {0};
    jdbc.query(
        COLLECTED.replace("GROUP BY employee_id", "WHERE employee_id IS NULL GROUP BY employee_id"),
        p,
        rs -> {
          office[0] = LedgerFlows.money(rs.getBigDecimal("amount"));
          officeReceipts[0] = rs.getInt("receipts");
        });
    BigDecimal target = sum(rows, true);
    BigDecimal collected = sum(rows, false);
    EmployeePerformance.Row totals =
        new EmployeePerformance.Row(
            null,
            null,
            "Total",
            null,
            target,
            collected,
            Periods.percent(collected, target),
            rows.stream().mapToInt(EmployeePerformance.Row::receipts).sum(),
            rows.stream().mapToInt(EmployeePerformance.Row::assignedCustomers).sum(),
            rows.stream()
                .map(EmployeePerformance.Row::cashInHand)
                .reduce(LedgerFlows.money(null), BigDecimal::add));
    return new EmployeePerformance(
        from, to, new ArrayList<>(rows), totals, office[0], officeReceipts[0]);
  }

  /** One employee's target for the period. */
  @Transactional(readOnly = true)
  public BigDecimal target(long employeeId, LocalDate from, LocalDate to) {
    MapSqlParameterSource p =
        new MapSqlParameterSource("from", from).addValue("to", to).addValue("employee", employeeId);
    List<BigDecimal> found =
        jdbc.query(
            DUE.replace("{employee}", "AND a.employee_id = :employee"),
            p,
            (rs, i) -> rs.getBigDecimal("target"));
    return LedgerFlows.money(found.isEmpty() ? null : found.getFirst());
  }

  private static BigDecimal sum(List<EmployeePerformance.Row> rows, boolean target) {
    return rows.stream()
        .map(r -> target ? r.target() : r.collected())
        .reduce(LedgerFlows.money(null), BigDecimal::add);
  }
}
