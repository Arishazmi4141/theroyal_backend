package com.theroyal.dashboard.service;

import com.theroyal.dashboard.dto.AdminSummary;
import com.theroyal.loan.calculation.LoanType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The ACTIVE loan book computed live from installments (D-58): arrears, overdue (beyond grace), due
 * today, DPD and delinquency follow the same rules as {@code LoanPositionCalculator} (spec §6), so
 * the dashboard never shows a stale figure even before the nightly job has run.
 */
@Component
public class LoanBook {

  /**
   * SQL condition on {@code loan_installments i} joined to {@code loan_accounts l}: the installment
   * was still part of a live loan on its due date. A loan that ended (closed, renewed or written
   * off) has no dues after the day it ended, so a renewal never counts the old and the new loan's
   * days twice (D-107).
   */
  public static final String DUE_WHILE_LIVE =
      "(l.status = 'ACTIVE' OR i.due_date <= (coalesce(l.closed_at, l.written_off_at)"
          + " AT TIME ZONE 'Asia/Kolkata')::date)";

  /**
   * Totals over the selected ACTIVE loans.
   *
   * @param remainingToday unpaid on installments due today or earlier
   * @param dueToday scheduled for today
   * @param overdueLoans loans with something unpaid beyond grace
   */
  public record Totals(
      int activeLoans,
      int customers,
      BigDecimal receivables,
      BigDecimal interestLeft,
      BigDecimal arrears,
      BigDecimal overdue,
      BigDecimal remainingToday,
      BigDecimal dueToday,
      int loansDue,
      int inArrears,
      int pastMaturity,
      int overdueLoans,
      BigDecimal interestCurrent,
      BigDecimal interestAtRisk,
      int atRisk) {}

  /** Live figures per ACTIVE loan; {@code {filter}} narrows the loans. */
  private static final String LIVE =
      """
      WITH live AS (
          SELECT l.id, l.loan_number, l.loan_type, l.customer_id, l.total_outstanding,
                 greatest(l.contract_interest_total - l.interest_recognized - l.interest_waived, 0)
                     AS interest_left,
                 coalesce(sum(r.remaining) FILTER (WHERE r.due_date < {today}), 0) AS arrears,
                 coalesce(sum(r.remaining) FILTER (WHERE r.due_date < {today} - l.grace_days), 0)
                     AS overdue,
                 coalesce(sum(r.remaining) FILTER (WHERE r.due_date <= {today}), 0)
                     AS remaining_today,
                 coalesce(sum(r.payable) FILTER (WHERE r.due_date = {today}), 0) AS due_today,
                 count(r.due_date) FILTER (WHERE r.due_date = {today}) > 0 AS due_today_flag,
                 min(r.due_date) FILTER (WHERE r.due_date < {today} AND r.remaining > 0)
                     AS oldest_unpaid,
                 CASE
                     WHEN {today} > l.expected_end_date AND l.total_outstanding > 0
                         THEN 'PAST_MATURITY'
                     WHEN bool_or(r.remaining > 0 AND r.due_date < {today} - l.grace_days)
                         THEN 'IN_ARREARS'
                     ELSE 'CURRENT'
                 END AS delinquency
            FROM loan_accounts l
            LEFT JOIN (SELECT loan_id, due_date,
                              expected_amount - waived_amount AS payable,
                              expected_amount - waived_amount - allocated_amount AS remaining
                         FROM loan_installments
                        WHERE superseded_by_version_id IS NULL) r ON r.loan_id = l.id
           WHERE l.status = 'ACTIVE' {filter}
           GROUP BY l.id)
      """;

  private final NamedParameterJdbcTemplate jdbc;

  public LoanBook(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * @param type null = all types
   * @param employeeId when set: only daily loans of customers currently assigned to the employee
   */
  @Transactional(readOnly = true)
  public Totals totals(LocalDate today, LoanType type, Long employeeId) {
    MapSqlParameterSource p = new MapSqlParameterSource("today", today);
    return totals(live(type, employeeId, p), p);
  }

  /** Totals over one customer's ACTIVE loans of the given types (A-04 profile). */
  @Transactional(readOnly = true)
  public Totals customerTotals(LocalDate today, long customerId, Set<LoanType> types) {
    MapSqlParameterSource p =
        new MapSqlParameterSource("today", today)
            .addValue("customer", customerId)
            .addValue("types", types.stream().map(Enum::name).toList());
    return totals(
        LIVE.replace("{today}", "CAST(:today AS date)")
            .replace("{filter}", " AND l.customer_id = :customer AND l.loan_type IN (:types)"),
        p);
  }

  private Totals totals(String live, MapSqlParameterSource p) {
    return jdbc.queryForObject(
        live
            + """
            SELECT count(*) AS active_loans,
                   count(DISTINCT customer_id) AS customers,
                   coalesce(sum(total_outstanding), 0) AS receivables,
                   coalesce(sum(interest_left), 0) AS interest_left,
                   coalesce(sum(arrears), 0) AS arrears,
                   coalesce(sum(overdue), 0) AS overdue,
                   coalesce(sum(remaining_today), 0) AS remaining_today,
                   coalesce(sum(due_today), 0) AS due_today,
                   count(*) FILTER (WHERE due_today_flag) AS loans_due,
                   count(*) FILTER (WHERE delinquency = 'IN_ARREARS') AS in_arrears,
                   count(*) FILTER (WHERE delinquency = 'PAST_MATURITY') AS past_maturity,
                   count(*) FILTER (WHERE overdue > 0) AS overdue_loans,
                   coalesce(sum(interest_left) FILTER (WHERE delinquency = 'CURRENT'), 0)
                       AS interest_current,
                   coalesce(sum(interest_left) FILTER (WHERE delinquency <> 'CURRENT'), 0)
                       AS interest_at_risk,
                   count(*) FILTER (WHERE delinquency <> 'CURRENT') AS at_risk
              FROM live
            """,
        p,
        (rs, i) ->
            new Totals(
                rs.getInt("active_loans"),
                rs.getInt("customers"),
                LedgerFlows.money(rs.getBigDecimal("receivables")),
                LedgerFlows.money(rs.getBigDecimal("interest_left")),
                LedgerFlows.money(rs.getBigDecimal("arrears")),
                LedgerFlows.money(rs.getBigDecimal("overdue")),
                LedgerFlows.money(rs.getBigDecimal("remaining_today")),
                LedgerFlows.money(rs.getBigDecimal("due_today")),
                rs.getInt("loans_due"),
                rs.getInt("in_arrears"),
                rs.getInt("past_maturity"),
                rs.getInt("overdue_loans"),
                LedgerFlows.money(rs.getBigDecimal("interest_current")),
                LedgerFlows.money(rs.getBigDecimal("interest_at_risk")),
                rs.getInt("at_risk")));
  }

  /** Loans with arrears, largest overdue amount first. */
  @Transactional(readOnly = true)
  public List<AdminSummary.OverdueLoan> topOverdue(LocalDate today, LoanType type, int limit) {
    MapSqlParameterSource p = new MapSqlParameterSource("today", today).addValue("limit", limit);
    return jdbc.query(
        live(type, null, p)
            + """
            SELECT v.loan_number, v.loan_type, c.full_name AS customer_name,
                   emp.full_name AS collector_name, v.arrears, v.overdue, v.oldest_unpaid,
                   v.delinquency
              FROM live v
              JOIN customers c ON c.id = v.customer_id
              LEFT JOIN employee_customer_assignments a
                     ON a.customer_id = v.customer_id AND a.valid_to IS NULL
              LEFT JOIN employees emp ON emp.id = a.employee_id
             WHERE v.arrears > 0
             ORDER BY v.overdue DESC, v.arrears DESC, v.loan_number
             LIMIT :limit
            """,
        p,
        (rs, i) -> {
          LocalDate oldest = rs.getObject("oldest_unpaid", LocalDate.class);
          return new AdminSummary.OverdueLoan(
              rs.getString("loan_number"),
              rs.getString("loan_type"),
              rs.getString("customer_name"),
              rs.getString("collector_name"),
              LedgerFlows.money(rs.getBigDecimal("arrears")),
              LedgerFlows.money(rs.getBigDecimal("overdue")),
              oldest == null ? 0 : Periods.days(oldest, today),
              rs.getString("delinquency"));
        });
  }

  /**
   * Runs {@code select} after the live CTE (for reports). {@code live} has one row per ACTIVE loan
   * of the type (null = all) with: id, loan_number, loan_type, customer_id, total_outstanding,
   * interest_left, arrears, overdue, remaining_today, due_today, due_today_flag, oldest_unpaid,
   * delinquency. {@code :today} is bound.
   */
  @Transactional(readOnly = true)
  public <T> List<T> query(
      LocalDate today,
      LoanType type,
      String select,
      MapSqlParameterSource params,
      RowMapper<T> mapper) {
    params.addValue("today", today);
    return jdbc.query(live(type, null, params) + select, params, mapper);
  }

  /** Live delinquency of one loan (used to check this SQL against the Java calculator). */
  @Transactional(readOnly = true)
  public String delinquency(String loanNumber, LocalDate today) {
    MapSqlParameterSource p = new MapSqlParameterSource("today", today).addValue("no", loanNumber);
    return jdbc.queryForObject(
        LIVE.replace("{today}", "CAST(:today AS date)").replace("{filter}", "")
            + " SELECT delinquency FROM live WHERE loan_number = :no",
        p,
        String.class);
  }

  private static String live(LoanType type, Long employeeId, MapSqlParameterSource p) {
    StringBuilder filter = new StringBuilder();
    if (type != null) {
      filter.append(" AND l.loan_type = :type");
      p.addValue("type", type.name());
    }
    if (employeeId != null) {
      filter.append(
          " AND l.loan_type = 'DAILY' AND EXISTS (SELECT 1 FROM employee_customer_assignments ea"
              + " WHERE ea.customer_id = l.customer_id AND ea.employee_id = :employee"
              + " AND ea.valid_to IS NULL)");
      p.addValue("employee", employeeId);
    }
    return LIVE.replace("{today}", "CAST(:today AS date)").replace("{filter}", filter);
  }
}
