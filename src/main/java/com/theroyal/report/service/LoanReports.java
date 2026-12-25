package com.theroyal.report.service;

import static com.theroyal.report.service.ReportSupport.date;
import static com.theroyal.report.service.ReportSupport.istDate;
import static com.theroyal.report.service.ReportSupport.money;
import static com.theroyal.report.service.ReportSupport.words;

import com.theroyal.dashboard.service.LoanBook;
import com.theroyal.dashboard.service.Periods;
import com.theroyal.report.model.ColumnKind;
import com.theroyal.report.model.FilterValue;
import com.theroyal.report.model.Report;
import com.theroyal.report.model.ReportColumn;
import com.theroyal.report.model.ReportParams;
import com.theroyal.report.model.ReportRow;
import com.theroyal.report.model.ReportType;
import com.theroyal.report.model.SummaryItem;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Loan and customer reports (A-26). Positions (outstanding, arrears, delinquency) are live as of
 * now from {@link LoanBook}, the same figures as the dashboard; events (closures, disbursements,
 * renewals, top-ups) are listed by their business date. Customer mobile numbers and documents are
 * left out of reports (data minimisation, §14).
 */
@Component
class LoanReports {

  private static final Set<String> DELINQUENCY = Set.of("CURRENT", "IN_ARREARS", "PAST_MATURITY");
  private static final Set<String> CLOSED = Set.of("CLOSED", "RENEWED", "WRITTEN_OFF");
  private static final Set<String> TOPUP =
      Set.of("REQUESTED", "APPROVED", "REJECTED", "DISBURSED", "CANCELLED");

  /** The customer's current collector (none for weekly/monthly-only customers). */
  private static final String COLLECTOR =
      """
       LEFT JOIN employee_customer_assignments ca
              ON ca.customer_id = c.id AND ca.valid_to IS NULL
       LEFT JOIN employees emp ON emp.id = ca.employee_id
      """;

  private final NamedParameterJdbcTemplate jdbc;
  private final LoanBook book;
  private final ReportLookups lookups;

  LoanReports(NamedParameterJdbcTemplate jdbc, LoanBook book, ReportLookups lookups) {
    this.jdbc = jdbc;
    this.book = book;
    this.lookups = lookups;
  }

  /** Per customer with an ACTIVE loan: what they owe now. */
  Report customerOutstanding(ReportParams params, LocalDate today, OffsetDateTime now) {
    List<FilterValue> filters = new ArrayList<>();
    MapSqlParameterSource p = new MapSqlParameterSource();
    String where = livePositionFilters(params, null, filters, p);
    List<ReportRow> rows =
        book.query(
            today,
            params.loanType(),
            """
            SELECT c.customer_ref, c.full_name, c.city, emp.full_name AS collector,
                   count(*) AS loans, sum(v.total_outstanding) AS outstanding,
                   sum(v.arrears) AS arrears, sum(v.overdue) AS overdue,
                   min(v.oldest_unpaid) AS oldest_unpaid
              FROM live v
              JOIN customers c ON c.id = v.customer_id
            """
                + COLLECTOR
                + " WHERE true "
                + where
                + """
                 GROUP BY c.id, c.customer_ref, c.full_name, c.city, emp.full_name
                 ORDER BY sum(v.total_outstanding) DESC, c.customer_ref
                """,
            p,
            (rs, i) -> {
              LocalDate oldest = date(rs, "oldest_unpaid");
              return ReportRow.line()
                  .put("customerRef", rs.getString("customer_ref"))
                  .put("customer", rs.getString("full_name"))
                  .put("city", rs.getString("city"))
                  .put("collector", rs.getString("collector"))
                  .put("loans", rs.getInt("loans"))
                  .put("outstanding", money(rs, "outstanding"))
                  .put("arrears", money(rs, "arrears"))
                  .put("overdue", money(rs, "overdue"))
                  .put("maxDpd", oldest == null ? 0 : Periods.days(oldest, today))
                  .build();
            });
    ReportRow totals = ReportSupport.sum(rows, "loans", "outstanding", "arrears", "overdue");
    return asOf(
        ReportType.CUSTOMER_OUTSTANDING,
        today,
        filters,
        List.of(
            new SummaryItem("Customers", rows.size(), ColumnKind.COUNT),
            new SummaryItem("Outstanding", or0(totals.get("outstanding")), ColumnKind.MONEY),
            new SummaryItem("Arrears", or0(totals.get("arrears")), ColumnKind.MONEY)),
        List.of(
            ReportColumn.text("customerRef", "Customer no."),
            ReportColumn.text("customer", "Customer"),
            ReportColumn.text("city", "City"),
            ReportColumn.text("collector", "Collector"),
            ReportColumn.count("loans", "Active loans"),
            ReportColumn.money("outstanding", "Outstanding"),
            ReportColumn.money("arrears", "Arrears"),
            ReportColumn.money("overdue", "Overdue"),
            ReportColumn.count("maxDpd", "Max DPD")),
        rows,
        totals,
        List.of(
            "Arrears: unpaid on installments due before today. Overdue: unpaid beyond the grace"
                + " days. DPD: days since the oldest unpaid installment."),
        now);
  }

  /** Every ACTIVE loan with its contract and live position. */
  Report activeLoans(ReportParams params, LocalDate today, OffsetDateTime now) {
    List<FilterValue> filters = new ArrayList<>();
    MapSqlParameterSource p = new MapSqlParameterSource();
    String where = livePositionFilters(params, "v.delinquency", filters, p);
    List<ReportRow> rows =
        book.query(
            today,
            params.loanType(),
            """
            SELECT v.loan_number, v.loan_type, c.full_name AS customer,
                   emp.full_name AS collector, l.disbursement_date,
                   l.original_principal + l.topup_principal_total AS principal, l.total_payable,
                   l.total_collected, v.total_outstanding, v.arrears, l.expected_end_date,
                   l.projected_completion_date, v.delinquency
              FROM live v
              JOIN loan_accounts l ON l.id = v.id
              JOIN customers c ON c.id = v.customer_id
            """
                + COLLECTOR
                + " WHERE true "
                + where
                + " ORDER BY l.disbursement_date, v.loan_number",
            p,
            (rs, i) ->
                ReportRow.line()
                    .put("loan", rs.getString("loan_number"))
                    .put("type", words(rs.getString("loan_type")))
                    .put("customer", rs.getString("customer"))
                    .put("collector", rs.getString("collector"))
                    .put("disbursedOn", date(rs, "disbursement_date"))
                    .put("principal", money(rs, "principal"))
                    .put("totalPayable", money(rs, "total_payable"))
                    .put("collected", money(rs, "total_collected"))
                    .put("outstanding", money(rs, "total_outstanding"))
                    .put("arrears", money(rs, "arrears"))
                    .put("contractEnd", date(rs, "expected_end_date"))
                    .put("projectedEnd", date(rs, "projected_completion_date"))
                    .put("delinquency", words(rs.getString("delinquency")))
                    .build());
    ReportRow totals =
        ReportSupport.sum(rows, "principal", "totalPayable", "collected", "outstanding", "arrears");
    return asOf(
        ReportType.ACTIVE_LOANS,
        today,
        filters,
        List.of(
            new SummaryItem("Active loans", rows.size(), ColumnKind.COUNT),
            new SummaryItem("Outstanding", or0(totals.get("outstanding")), ColumnKind.MONEY),
            new SummaryItem("Arrears", or0(totals.get("arrears")), ColumnKind.MONEY)),
        List.of(
            ReportColumn.text("loan", "Loan"),
            ReportColumn.text("type", "Type"),
            ReportColumn.text("customer", "Customer"),
            ReportColumn.text("collector", "Collector"),
            ReportColumn.date("disbursedOn", "Disbursed"),
            ReportColumn.money("principal", "Principal"),
            ReportColumn.money("totalPayable", "Total payable"),
            ReportColumn.money("collected", "Collected"),
            ReportColumn.money("outstanding", "Outstanding"),
            ReportColumn.money("arrears", "Arrears"),
            ReportColumn.date("contractEnd", "Contract end"),
            ReportColumn.date("projectedEnd", "Projected end"),
            ReportColumn.text("delinquency", "State")),
        rows,
        totals,
        List.of(
            "Principal includes top-ups. Projected end moves with unpaid and advance"
                + " installments; a loan stays active until it is fully paid and closed."),
        now);
  }

  /** ACTIVE loans with arrears, largest overdue amount first. */
  Report overdueLoans(ReportParams params, LocalDate today, OffsetDateTime now) {
    List<FilterValue> filters = new ArrayList<>();
    MapSqlParameterSource p = new MapSqlParameterSource();
    String where = livePositionFilters(params, "v.delinquency", filters, p);
    List<ReportRow> rows =
        book.query(
            today,
            params.loanType(),
            """
            SELECT v.loan_number, v.loan_type, c.full_name AS customer,
                   emp.full_name AS collector, v.total_outstanding, v.arrears, v.overdue,
                   v.oldest_unpaid, l.last_payment_date, v.delinquency
              FROM live v
              JOIN loan_accounts l ON l.id = v.id
              JOIN customers c ON c.id = v.customer_id
            """
                + COLLECTOR
                + " WHERE v.arrears > 0 "
                + where
                + " ORDER BY v.overdue DESC, v.arrears DESC, v.loan_number",
            p,
            (rs, i) -> {
              LocalDate oldest = date(rs, "oldest_unpaid");
              return ReportRow.line()
                  .put("loan", rs.getString("loan_number"))
                  .put("type", words(rs.getString("loan_type")))
                  .put("customer", rs.getString("customer"))
                  .put("collector", rs.getString("collector"))
                  .put("outstanding", money(rs, "total_outstanding"))
                  .put("arrears", money(rs, "arrears"))
                  .put("overdue", money(rs, "overdue"))
                  .put("oldestUnpaid", oldest)
                  .put("dpd", oldest == null ? 0 : Periods.days(oldest, today))
                  .put("lastPayment", date(rs, "last_payment_date"))
                  .put("delinquency", words(rs.getString("delinquency")))
                  .build();
            });
    ReportRow totals = ReportSupport.sum(rows, "outstanding", "arrears", "overdue");
    return asOf(
        ReportType.OVERDUE_LOANS,
        today,
        filters,
        List.of(
            new SummaryItem("Loans in arrears", rows.size(), ColumnKind.COUNT),
            new SummaryItem("Arrears", or0(totals.get("arrears")), ColumnKind.MONEY),
            new SummaryItem("Overdue beyond grace", or0(totals.get("overdue")), ColumnKind.MONEY)),
        List.of(
            ReportColumn.text("loan", "Loan"),
            ReportColumn.text("type", "Type"),
            ReportColumn.text("customer", "Customer"),
            ReportColumn.text("collector", "Collector"),
            ReportColumn.money("outstanding", "Outstanding"),
            ReportColumn.money("arrears", "Arrears"),
            ReportColumn.money("overdue", "Overdue"),
            ReportColumn.date("oldestUnpaid", "Oldest unpaid"),
            ReportColumn.count("dpd", "DPD"),
            ReportColumn.date("lastPayment", "Last payment"),
            ReportColumn.text("delinquency", "State")),
        rows,
        totals,
        List.of(
            "Arrears: unpaid on installments due before today. Overdue: unpaid beyond the grace"
                + " days."),
        now);
  }

  /** Loans closed, renewed or written off in the period (by their closing date, IST). */
  Report closedLoans(ReportParams params, LocalDate today, OffsetDateTime now) {
    LocalDate[] range = Periods.resolve(params.from(), params.to(), today);
    List<FilterValue> filters = new ArrayList<>();
    MapSqlParameterSource p = new MapSqlParameterSource("from", range[0]).addValue("to", range[1]);
    StringBuilder where = new StringBuilder(typeFilter(params, "x.loan_type", filters, p));
    String status = ReportSupport.oneOf(params.status(), "status", CLOSED);
    if (status != null) {
      where.append(" AND x.status = :status");
      p.addValue("status", status);
      filters.add(new FilterValue("Status", words(status)));
    }
    List<ReportRow> rows =
        jdbc.query(
            "SELECT * FROM (SELECT l.loan_number, l.loan_type, l.status, c.full_name AS customer,"
                + " l.disbursement_date, coalesce("
                + istDate("l.closed_at")
                + ", "
                + istDate("l.written_off_at")
                + ") AS closed_on,"
                + """
                 l.original_principal + l.topup_principal_total AS principal,
                 l.total_collected, l.interest_recognized, l.interest_waived,
                 l.principal_written_off
                  FROM loan_accounts l
                  JOIN customers c ON c.id = l.customer_id
                 WHERE l.status IN ('CLOSED', 'RENEWED', 'WRITTEN_OFF')) x
                 WHERE x.closed_on BETWEEN :from AND :to
                """
                + where
                + " ORDER BY x.closed_on, x.loan_number",
            p,
            (rs, i) -> {
              LocalDate disbursed = date(rs, "disbursement_date");
              LocalDate closed = date(rs, "closed_on");
              return ReportRow.line()
                  .put("loan", rs.getString("loan_number"))
                  .put("type", words(rs.getString("loan_type")))
                  .put("status", words(rs.getString("status")))
                  .put("customer", rs.getString("customer"))
                  .put("disbursedOn", disbursed)
                  .put("closedOn", closed)
                  .put("days", Periods.days(disbursed, closed))
                  .put("principal", money(rs, "principal"))
                  .put("collected", money(rs, "total_collected"))
                  .put("interest", money(rs, "interest_recognized"))
                  .put("waived", money(rs, "interest_waived"))
                  .put("writtenOff", money(rs, "principal_written_off"))
                  .build();
            });
    ReportRow totals =
        ReportSupport.sum(rows, "principal", "collected", "interest", "waived", "writtenOff");
    return new Report(
        ReportType.CLOSED_LOANS.code(),
        ReportType.CLOSED_LOANS.title(),
        range[0],
        range[1],
        filters,
        List.of(
            new SummaryItem("Loans", rows.size(), ColumnKind.COUNT),
            new SummaryItem("Interest earned", or0(totals.get("interest")), ColumnKind.MONEY)),
        List.of(
            ReportColumn.text("loan", "Loan"),
            ReportColumn.text("type", "Type"),
            ReportColumn.text("status", "Status"),
            ReportColumn.text("customer", "Customer"),
            ReportColumn.date("disbursedOn", "Disbursed"),
            ReportColumn.date("closedOn", "Closed"),
            ReportColumn.count("days", "Days"),
            ReportColumn.money("principal", "Principal"),
            ReportColumn.money("collected", "Collected"),
            ReportColumn.money("interest", "Interest earned"),
            ReportColumn.money("waived", "Waived"),
            ReportColumn.money("writtenOff", "Written off")),
        rows,
        totals,
        List.of(
            "Renewed loans were settled by a renewal (carry-forward) or closed before one.",
            "Collected includes renewal settlements; interest earned is what the loan"
                + " recognised after its principal was recovered."),
        now,
        true);
  }

  /**
   * Money lent in the period: new loans, renewals (net cash), top-ups, less cancelled loans'
   * reversals.
   */
  Report disbursements(ReportParams params, LocalDate today, OffsetDateTime now) {
    LocalDate[] range = Periods.resolve(params.from(), params.to(), today);
    List<FilterValue> filters = new ArrayList<>();
    MapSqlParameterSource p = new MapSqlParameterSource("from", range[0]).addValue("to", range[1]);
    String where = typeFilter(params, "x.loan_type", filters, p);
    List<ReportRow> rows =
        jdbc.query(
            """
            SELECT * FROM (
                SELECT l.disbursement_date AS d,
                       CASE WHEN r.id IS NULL THEN 'NEW' ELSE 'RENEWAL' END AS kind,
                       l.loan_number, l.loan_type, c.full_name AS customer,
                       l.original_principal AS principal,
                       coalesce(r.net_cash_disbursed, l.original_principal) AS net_cash,
                       l.disbursement_method AS method
                  FROM loan_accounts l
                  JOIN customers c ON c.id = l.customer_id
                  LEFT JOIN loan_renewals r ON r.new_loan_id = l.id
                 WHERE l.status <> 'DRAFT'
                   AND l.disbursement_date BETWEEN :from AND :to
                UNION ALL
                SELECT j.txn_date, 'CANCELLED', l.loan_number, l.loan_type, c.full_name,
                       -l.original_principal, -l.original_principal, l.disbursement_method
                  FROM ledger_journals j
                  JOIN loan_accounts l ON l.id = j.loan_id
                  JOIN customers c ON c.id = l.customer_id
                 WHERE j.txn_type = 'DISBURSEMENT_REVERSAL'
                   AND j.txn_date BETWEEN :from AND :to
                UNION ALL
                SELECT j.txn_date, 'TOPUP', l.loan_number, l.loan_type, c.full_name,
                       t.amount, t.amount, t.disbursement_method
                  FROM loan_topups t
                  JOIN ledger_journals j ON j.topup_id = t.id
                  JOIN loan_accounts l ON l.id = t.loan_id
                  JOIN customers c ON c.id = l.customer_id
                 WHERE t.status = 'DISBURSED' AND j.txn_date BETWEEN :from AND :to) x
             WHERE true
            """
                + where
                + " ORDER BY x.d, x.loan_number, x.kind",
            p,
            (rs, i) ->
                ReportRow.line()
                    .put("date", date(rs, "d"))
                    .put("kind", kind(rs.getString("kind")))
                    .put("loan", rs.getString("loan_number"))
                    .put("type", words(rs.getString("loan_type")))
                    .put("customer", rs.getString("customer"))
                    .put("principal", money(rs, "principal"))
                    .put("netCash", money(rs, "net_cash"))
                    .put("method", words(rs.getString("method")))
                    .build());
    ReportRow totals = ReportSupport.sum(rows, "principal", "netCash");
    return new Report(
        ReportType.DISBURSEMENTS.code(),
        ReportType.DISBURSEMENTS.title(),
        range[0],
        range[1],
        filters,
        List.of(
            new SummaryItem("Disbursements", rows.size(), ColumnKind.COUNT),
            new SummaryItem("Principal lent", or0(totals.get("principal")), ColumnKind.MONEY),
            new SummaryItem("Cash paid out", or0(totals.get("netCash")), ColumnKind.MONEY)),
        List.of(
            ReportColumn.date("date", "Date"),
            ReportColumn.text("kind", "Kind"),
            ReportColumn.text("loan", "Loan"),
            ReportColumn.text("type", "Type"),
            ReportColumn.text("customer", "Customer"),
            ReportColumn.money("principal", "Principal lent"),
            ReportColumn.money("netCash", "Cash paid out"),
            ReportColumn.text("method", "Method")),
        rows,
        totals,
        List.of(
            "A carry-forward renewal pays out only the new principal less the old loan's"
                + " settled balance.",
            "Disbursements are money lent, not expenses.",
            "A cancelled loan keeps its line on the day it was disbursed and has a negative"
                + " line on the day it was cancelled."),
        now,
        true);
  }

  /** Renewals dated in the period (A-20 columns). */
  Report renewals(ReportParams params, LocalDate today, OffsetDateTime now) {
    LocalDate[] range = Periods.resolve(params.from(), params.to(), today);
    List<FilterValue> filters = new ArrayList<>();
    MapSqlParameterSource p = new MapSqlParameterSource("from", range[0]).addValue("to", range[1]);
    String where = typeFilter(params, "n.loan_type", filters, p);
    List<ReportRow> rows =
        jdbc.query(
            """
            SELECT r.renewal_date, r.mode, o.loan_number AS old_loan, n.loan_number AS new_loan,
                   n.loan_type, c.full_name AS customer, r.old_outstanding, r.waived_amount,
                   r.carried_forward_amount, n.original_principal AS new_principal,
                   r.net_cash_disbursed, u.full_name AS created_by
              FROM loan_renewals r
              JOIN loan_accounts o ON o.id = r.old_loan_id
              JOIN loan_accounts n ON n.id = r.new_loan_id
              JOIN customers c ON c.id = n.customer_id
              JOIN users u ON u.id = r.created_by
             WHERE r.renewal_date BETWEEN :from AND :to
            """
                + where
                + " ORDER BY r.renewal_date, n.loan_number",
            p,
            (rs, i) ->
                ReportRow.line()
                    .put("date", date(rs, "renewal_date"))
                    .put("mode", words(rs.getString("mode")))
                    .put("oldLoan", rs.getString("old_loan"))
                    .put("newLoan", rs.getString("new_loan"))
                    .put("type", words(rs.getString("loan_type")))
                    .put("customer", rs.getString("customer"))
                    .put("oldOutstanding", money(rs, "old_outstanding"))
                    .put("waived", money(rs, "waived_amount"))
                    .put("carriedForward", money(rs, "carried_forward_amount"))
                    .put("newPrincipal", money(rs, "new_principal"))
                    .put("netCash", money(rs, "net_cash_disbursed"))
                    .put("by", rs.getString("created_by"))
                    .build());
    ReportRow totals =
        ReportSupport.sum(
            rows, "oldOutstanding", "waived", "carriedForward", "newPrincipal", "netCash");
    return new Report(
        ReportType.RENEWALS.code(),
        ReportType.RENEWALS.title(),
        range[0],
        range[1],
        filters,
        List.of(
            new SummaryItem("Renewals", rows.size(), ColumnKind.COUNT),
            new SummaryItem("Cash paid out", or0(totals.get("netCash")), ColumnKind.MONEY)),
        List.of(
            ReportColumn.date("date", "Date"),
            ReportColumn.text("mode", "Mode"),
            ReportColumn.text("oldLoan", "Old loan"),
            ReportColumn.text("newLoan", "New loan"),
            ReportColumn.text("type", "Type"),
            ReportColumn.text("customer", "Customer"),
            ReportColumn.money("oldOutstanding", "Old outstanding"),
            ReportColumn.money("waived", "Waived"),
            ReportColumn.money("carriedForward", "Carried forward"),
            ReportColumn.money("newPrincipal", "New principal"),
            ReportColumn.money("netCash", "Net cash"),
            ReportColumn.text("by", "By")),
        rows,
        totals,
        List.of(),
        now,
        true);
  }

  /** Top-up requests decided (or, if open, requested) in the period. */
  Report topups(ReportParams params, LocalDate today, OffsetDateTime now) {
    LocalDate[] range = Periods.resolve(params.from(), params.to(), today);
    List<FilterValue> filters = new ArrayList<>();
    MapSqlParameterSource p = new MapSqlParameterSource("from", range[0]).addValue("to", range[1]);
    StringBuilder where = new StringBuilder(typeFilter(params, "x.loan_type", filters, p));
    String status = ReportSupport.oneOf(params.status(), "status", TOPUP);
    if (status != null) {
      where.append(" AND x.status = :status");
      p.addValue("status", status);
      filters.add(new FilterValue("Status", words(status)));
    }
    List<ReportRow> rows =
        jdbc.query(
            "SELECT * FROM (SELECT "
                + istDate("t.requested_at")
                + " AS requested_on, "
                + istDate("t.decided_at")
                + " AS decided_on,"
                + """
                 l.loan_number, l.loan_type, c.full_name AS customer, t.status,
                 t.requested_amount, t.amount, t.interest_amount, t.new_installment_amount,
                 t.effective_date, rq.full_name AS requested_by, dc.full_name AS decided_by
                  FROM loan_topups t
                  JOIN loan_accounts l ON l.id = t.loan_id
                  JOIN customers c ON c.id = l.customer_id
                  JOIN users rq ON rq.id = t.requested_by
                  LEFT JOIN users dc ON dc.id = t.decided_by) x
                 WHERE coalesce(x.decided_on, x.requested_on) BETWEEN :from AND :to
                """
                + where
                + " ORDER BY coalesce(x.decided_on, x.requested_on), x.loan_number",
            p,
            (rs, i) ->
                ReportRow.line()
                    .put("requestedOn", date(rs, "requested_on"))
                    .put("decidedOn", date(rs, "decided_on"))
                    .put("loan", rs.getString("loan_number"))
                    .put("type", words(rs.getString("loan_type")))
                    .put("customer", rs.getString("customer"))
                    .put("status", words(rs.getString("status")))
                    .put("requested", money(rs, "requested_amount"))
                    .put("amount", nullableMoney(rs.getBigDecimal("amount")))
                    .put("interest", nullableMoney(rs.getBigDecimal("interest_amount")))
                    .put("installment", nullableMoney(rs.getBigDecimal("new_installment_amount")))
                    .put("effective", date(rs, "effective_date"))
                    .put("requestedBy", rs.getString("requested_by"))
                    .put("decidedBy", rs.getString("decided_by"))
                    .build());
    ReportRow totals = ReportSupport.sum(rows, "requested", "amount", "interest");
    return new Report(
        ReportType.TOPUPS.code(),
        ReportType.TOPUPS.title(),
        range[0],
        range[1],
        filters,
        List.of(
            new SummaryItem("Requests", rows.size(), ColumnKind.COUNT),
            new SummaryItem("Approved amount", or0(totals.get("amount")), ColumnKind.MONEY)),
        List.of(
            ReportColumn.date("requestedOn", "Requested"),
            ReportColumn.date("decidedOn", "Decided"),
            ReportColumn.text("loan", "Loan"),
            ReportColumn.text("type", "Type"),
            ReportColumn.text("customer", "Customer"),
            ReportColumn.text("status", "Status"),
            ReportColumn.money("requested", "Requested amount"),
            ReportColumn.money("amount", "Approved amount"),
            ReportColumn.money("interest", "Interest"),
            ReportColumn.money("installment", "New installment"),
            ReportColumn.date("effective", "Effective"),
            ReportColumn.text("requestedBy", "Requested by"),
            ReportColumn.text("decidedBy", "Decided by")),
        rows,
        totals,
        List.of("A request is listed by its decision date, or its request date while open."),
        now,
        true);
  }

  /** Loan type, current collector and (optionally) delinquency filters on the live CTE. */
  private String livePositionFilters(
      ReportParams params,
      String delinquencyColumn,
      List<FilterValue> filters,
      MapSqlParameterSource p) {
    ReportSupport.addLoanType(filters, params.loanType());
    StringBuilder where = new StringBuilder();
    if (params.employeeId() != null) {
      ReportLookups.EmployeeRef e = lookups.employee(params.employeeId());
      where.append(" AND ca.employee_id = :employee");
      p.addValue("employee", e.id());
      filters.add(new FilterValue("Collector", e.display()));
    }
    if (delinquencyColumn != null) {
      String d = ReportSupport.oneOf(params.delinquency(), "delinquency", DELINQUENCY);
      if (d != null) {
        where.append(" AND ").append(delinquencyColumn).append(" = :delinquency");
        p.addValue("delinquency", d);
        filters.add(new FilterValue("State", words(d)));
      }
    }
    return where.toString();
  }

  private static String typeFilter(
      ReportParams params, String column, List<FilterValue> filters, MapSqlParameterSource p) {
    if (params.loanType() == null) {
      return "";
    }
    ReportSupport.addLoanType(filters, params.loanType());
    p.addValue("type", params.loanType().name());
    return " AND " + column + " = :type";
  }

  private static Report asOf(
      ReportType type,
      LocalDate today,
      List<FilterValue> filters,
      List<SummaryItem> summary,
      List<ReportColumn> columns,
      List<ReportRow> rows,
      ReportRow totals,
      List<String> notes,
      OffsetDateTime now) {
    return new Report(
        type.code(),
        type.title(),
        null,
        today,
        filters,
        summary,
        columns,
        rows,
        totals,
        notes,
        now,
        true);
  }

  private static String kind(String code) {
    return switch (code) {
      case "NEW" -> "New loan";
      case "RENEWAL" -> "Renewal";
      case "CANCELLED" -> "Cancelled (reversal)";
      default -> "Top-up";
    };
  }

  private static BigDecimal nullableMoney(BigDecimal value) {
    return value == null ? null : value.setScale(2);
  }

  private static Object or0(Object value) {
    return value == null ? money(null) : value;
  }
}
