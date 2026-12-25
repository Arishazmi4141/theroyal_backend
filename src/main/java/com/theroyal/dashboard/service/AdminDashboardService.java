package com.theroyal.dashboard.service;

import com.theroyal.common.time.BusinessTime;
import com.theroyal.dashboard.dto.AdminSummary;
import com.theroyal.dashboard.dto.ChartResponse;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.scheduler.dto.JobRunResponse;
import com.theroyal.scheduler.service.JobRuns;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The admin dashboard summary and charts (A-01, A-23; spec §15). Read only. */
@Service
public class AdminDashboardService {

  /** The charts of A-01; {@code employees} is served by {@link PerformanceService}. */
  public enum Chart {
    COLLECTIONS,
    DISBURSEMENTS,
    RECOVERY,
    OUTSTANDING,
    PROFIT
  }

  static final int TOP_OVERDUE = 10;

  private final LedgerFlows flows;
  private final LoanBook book;
  private final JobRuns runs;
  private final NamedParameterJdbcTemplate jdbc;
  private final BusinessTime time;

  public AdminDashboardService(
      LedgerFlows flows,
      LoanBook book,
      JobRuns runs,
      NamedParameterJdbcTemplate jdbc,
      BusinessTime time) {
    this.flows = flows;
    this.book = book;
    this.runs = runs;
    this.jdbc = jdbc;
    this.time = time;
  }

  @Transactional(readOnly = true)
  public AdminSummary summary(LocalDate from, LocalDate to, LoanType type) {
    LocalDate today = time.today();
    LocalDate[] range = Periods.resolve(from, to, today);
    LoanBook.Totals live = book.totals(today, type, null);

    LedgerFlows.Flows todayFlows = flows.total(today, today, type);
    AdminSummary.Today todayStrip =
        new AdminSummary.Today(
            live.dueToday(),
            todayFlows.received(),
            Periods.percent(todayFlows.received(), live.dueToday()),
            live.remainingToday(),
            live.overdue(),
            live.loansDue(),
            receiptsOn(today, type));

    MapSqlParameterSource p = new MapSqlParameterSource();
    String typeFilter = "";
    if (type != null) {
      typeFilter = " AND loan_type = :type";
      p.addValue("type", type.name());
    }
    Map<String, Object> loans =
        jdbc.queryForMap(
            "SELECT coalesce(sum(original_principal + topup_principal_total - principal_recovered"
                + " - principal_written_off) FILTER (WHERE status NOT IN ('DRAFT', 'CANCELLED')),"
                + " 0) AS principal,"
                + " count(*) FILTER (WHERE status = 'CLOSED') AS closed,"
                + " count(*) FILTER (WHERE status = 'RENEWED') AS renewed"
                + " FROM loan_accounts WHERE true"
                + typeFilter,
            p);
    AdminSummary.Position position =
        new AdminSummary.Position(
            LedgerFlows.money((BigDecimal) loans.get("principal")),
            live.receivables(),
            live.interestLeft(),
            live.arrears(),
            live.overdue(),
            live.activeLoans(),
            live.inArrears(),
            live.pastMaturity(),
            live.customers(),
            ((Number) loans.get("closed")).intValue(),
            ((Number) loans.get("renewed")).intValue());

    LedgerFlows.Flows period = flows.total(range[0], range[1], type);
    BigDecimal expenses =
        type == null ? period.expenses() : flows.total(range[0], range[1], null).expenses();
    BigDecimal[] efficiency = dueAndCollected(range[0], range[1], type);
    AdminSummary.Period periodBlock =
        new AdminSummary.Period(
            period.disbursed(),
            period.lent(),
            period.received(),
            period.principal(),
            period.interest(),
            period.renewalInterest(),
            period.recoveries(),
            period.writeOffs(),
            expenses,
            period.contribution(),
            type == null ? period.contribution().subtract(expenses) : null,
            efficiency[0],
            efficiency[1],
            Periods.percent(efficiency[1], efficiency[0]));

    LedgerFlows.Flows toDate = flows.total(null, today, type);
    BigDecimal realizedToDate =
        type == null ? toDate.contribution().subtract(toDate.expenses()) : null;
    AdminSummary.Estimate estimate =
        new AdminSummary.Estimate(
            realizedToDate,
            toDate.contribution(),
            live.interestCurrent(),
            realizedToDate == null ? null : realizedToDate.add(live.interestCurrent()),
            live.interestAtRisk(),
            live.atRisk());

    return new AdminSummary(
        today,
        time.now(),
        range[0],
        range[1],
        type == null ? null : type.name(),
        todayStrip,
        position,
        business(),
        periodBlock,
        estimate,
        book.topOverdue(today, type, TOP_OVERDUE),
        actionItems(today, type));
  }

  @Transactional(readOnly = true)
  public ChartResponse chart(
      Chart chart, Granularity g, LocalDate from, LocalDate to, LoanType type) {
    LocalDate[] range = Periods.resolve(from, to, time.today());
    List<Periods.Bucket> buckets = Periods.buckets(range[0], range[1], g);
    String loanType = type == null ? null : type.name();
    if (chart == Chart.COLLECTIONS) {
      return collections(g, range, buckets, type);
    }
    Map<LocalDate, LedgerFlows.Flows> byBucket = flows.byBucket(range[0], range[1], type, g);
    Map<LocalDate, LedgerFlows.Flows> expensesByBucket =
        type == null || chart != Chart.PROFIT
            ? byBucket
            : flows.byBucket(range[0], range[1], null, g);
    List<String> series =
        switch (chart) {
          case DISBURSEMENTS -> List.of("disbursed", "grossNewLending");
          case RECOVERY -> List.of("cashReceived", "principalRecovered", "interestEarned");
          case OUTSTANDING -> List.of("principalOutstanding");
          case PROFIT ->
              type == null
                  ? List.of("interest", "recoveries", "expenses", "writeOffs", "realizedProfit")
                  : List.of("interest", "recoveries", "expenses", "writeOffs", "contribution");
          case COLLECTIONS -> throw new IllegalStateException();
        };
    BigDecimal outstanding =
        chart == Chart.OUTSTANDING ? flows.receivableBefore(range[0], type) : BigDecimal.ZERO;
    List<ChartResponse.Bucket> out = new ArrayList<>();
    for (Periods.Bucket b : buckets) {
      LedgerFlows.Flows f = byBucket.getOrDefault(b.key(), LedgerFlows.Flows.ZERO);
      Map<String, BigDecimal> values = new LinkedHashMap<>();
      switch (chart) {
        case DISBURSEMENTS -> {
          values.put("disbursed", f.disbursed());
          values.put("grossNewLending", f.lent());
        }
        case RECOVERY -> {
          values.put("cashReceived", f.received());
          values.put("principalRecovered", f.principal());
          values.put("interestEarned", f.interest().add(f.renewalInterest()));
        }
        case OUTSTANDING -> {
          outstanding = outstanding.add(f.receivableChange());
          values.put("principalOutstanding", LedgerFlows.money(outstanding));
        }
        case PROFIT -> {
          BigDecimal expenses =
              expensesByBucket.getOrDefault(b.key(), LedgerFlows.Flows.ZERO).expenses();
          values.put("interest", f.interest().add(f.renewalInterest()));
          values.put("recoveries", f.recoveries());
          values.put("expenses", expenses);
          values.put("writeOffs", f.writeOffs());
          if (type == null) {
            values.put("realizedProfit", f.contribution().subtract(expenses));
          } else {
            values.put("contribution", f.contribution());
          }
        }
        case COLLECTIONS -> throw new IllegalStateException();
      }
      out.add(new ChartResponse.Bucket(b.start(), b.end(), values, null));
    }
    return new ChartResponse(
        chart.name().toLowerCase(java.util.Locale.ROOT),
        g.name(),
        range[0],
        range[1],
        loanType,
        series,
        out);
  }

  // ------------------------------------------------------------------ parts

  /** Collections by method per bucket: receipts by payment date, reversals by posting date. */
  private ChartResponse collections(
      Granularity g, LocalDate[] range, List<Periods.Bucket> buckets, LoanType type) {
    MapSqlParameterSource p = new MapSqlParameterSource("from", range[0]).addValue("to", range[1]);
    String typeFilter = "";
    if (type != null) {
      typeFilter = " AND l.loan_type = :type";
      p.addValue("type", type.name());
    }
    String bucket = "date_trunc('" + g.sqlUnit() + "', d::timestamp)::date";
    Map<LocalDate, Map<String, BigDecimal>> values = new HashMap<>();
    Map<LocalDate, Long> counts = new HashMap<>();
    jdbc.query(
        "SELECT "
            + bucket
            + " AS bucket, method, sum(amount) AS amount, sum(receipts) AS receipts,"
            + " sum(reversed) AS reversed FROM ("
            + " SELECT p.payment_date AS d, p.method, p.amount, 1 AS receipts, 0 AS reversed"
            + " FROM payments p JOIN loan_accounts l ON l.id = p.loan_id"
            + " WHERE p.method <> 'RENEWAL' AND p.payment_date BETWEEN :from AND :to"
            + typeFilter
            + " UNION ALL"
            + " SELECT j.txn_date, p.method, -p.amount, 0, p.amount"
            + " FROM payment_reversals r JOIN payments p ON p.id = r.payment_id"
            + " JOIN ledger_journals j ON j.id = r.journal_id"
            + " JOIN loan_accounts l ON l.id = p.loan_id"
            + " WHERE p.method <> 'RENEWAL' AND j.txn_date BETWEEN :from AND :to"
            + typeFilter
            + ") x GROUP BY 1, 2",
        p,
        rs -> {
          LocalDate key = rs.getObject("bucket", LocalDate.class);
          Map<String, BigDecimal> v = values.computeIfAbsent(key, k -> emptyCollections());
          BigDecimal amount = LedgerFlows.money(rs.getBigDecimal("amount"));
          v.merge(rs.getString("method"), amount, BigDecimal::add);
          v.merge("total", amount, BigDecimal::add);
          v.merge("reversed", LedgerFlows.money(rs.getBigDecimal("reversed")), BigDecimal::add);
          counts.merge(key, rs.getLong("receipts"), Long::sum);
        });
    List<ChartResponse.Bucket> out = new ArrayList<>();
    for (Periods.Bucket b : buckets) {
      out.add(
          new ChartResponse.Bucket(
              b.start(),
              b.end(),
              values.getOrDefault(b.key(), emptyCollections()),
              counts.getOrDefault(b.key(), 0L)));
    }
    return new ChartResponse(
        "collections",
        g.name(),
        range[0],
        range[1],
        type == null ? null : type.name(),
        List.of("CASH", "UPI", "BANK_TRANSFER", "OTHER", "total", "reversed"),
        out);
  }

  private static Map<String, BigDecimal> emptyCollections() {
    Map<String, BigDecimal> v = new LinkedHashMap<>();
    for (String k : List.of("CASH", "UPI", "BANK_TRANSFER", "OTHER", "total", "reversed")) {
      v.put(k, LedgerFlows.money(null));
    }
    return v;
  }

  private AdminSummary.Business business() {
    Map<String, Object> m =
        jdbc.queryForMap(
            """
            SELECT coalesce(sum(e.credit - e.debit) FILTER (WHERE a.code = '3000'), 0)
                   - coalesce(sum(e.debit - e.credit) FILTER (WHERE a.code = '3100'), 0)
                       AS capital,
                   coalesce(sum(e.debit - e.credit) FILTER (WHERE a.code = '1000'), 0) AS cash,
                   coalesce(sum(e.debit - e.credit) FILTER (WHERE a.code = '1100'), 0) AS bank,
                   coalesce(sum(e.debit - e.credit) FILTER (WHERE a.parent_code = '1010'), 0)
                       AS with_employees,
                   (SELECT count(*) FROM employees WHERE status = 'ACTIVE') AS employees,
                   (SELECT count(*) FROM customers WHERE status = 'ACTIVE') AS customers
              FROM ledger_entries e JOIN ledger_accounts a ON a.id = e.account_id
            """,
            new MapSqlParameterSource());
    return new AdminSummary.Business(
        LedgerFlows.money((BigDecimal) m.get("capital")),
        LedgerFlows.money((BigDecimal) m.get("cash")),
        LedgerFlows.money((BigDecimal) m.get("bank")),
        LedgerFlows.money((BigDecimal) m.get("with_employees")),
        ((Number) m.get("employees")).intValue(),
        ((Number) m.get("customers")).intValue());
  }

  /** [due in the period, paid on it by the end of the period] (collection efficiency, spec §15). */
  private BigDecimal[] dueAndCollected(LocalDate from, LocalDate to, LoanType type) {
    MapSqlParameterSource p = new MapSqlParameterSource("from", from).addValue("to", to);
    String typeFilter = "";
    if (type != null) {
      typeFilter = " AND l.loan_type = :type";
      p.addValue("type", type.name());
    }
    Map<String, Object> m =
        jdbc.queryForMap(
            """
            WITH paid AS (
                SELECT pa.installment_id, sum(pa.amount) AS amount
                  FROM payment_allocations pa JOIN payments p ON p.id = pa.payment_id
                 WHERE p.status = 'POSTED' AND p.payment_date <= :to
                 GROUP BY pa.installment_id)
            SELECT coalesce(sum(CASE WHEN i.superseded_by_version_id IS NULL OR i.due_date < sv.effective_date
                                     THEN i.expected_amount - i.waived_amount
                                     ELSE i.allocated_amount END), 0) AS due,
                   coalesce(sum(paid.amount), 0) AS paid
              FROM loan_installments i
              JOIN loan_accounts l ON l.id = i.loan_id
              LEFT JOIN loan_schedule_versions sv ON sv.id = i.superseded_by_version_id
              LEFT JOIN paid ON paid.installment_id = i.id
             WHERE i.due_date BETWEEN :from AND :to
               AND l.status NOT IN ('DRAFT', 'CANCELLED')
               AND\
            """
                + LoanBook.DUE_WHILE_LIVE
                + typeFilter,
            p);
    return new BigDecimal[] {
      LedgerFlows.money((BigDecimal) m.get("due")), LedgerFlows.money((BigDecimal) m.get("paid"))
    };
  }

  private int receiptsOn(LocalDate day, LoanType type) {
    MapSqlParameterSource p = new MapSqlParameterSource("day", day);
    String typeFilter = "";
    if (type != null) {
      typeFilter = " AND l.loan_type = :type";
      p.addValue("type", type.name());
    }
    Integer n =
        jdbc.queryForObject(
            "SELECT count(*) FROM payments p JOIN loan_accounts l ON l.id = p.loan_id"
                + " WHERE p.status = 'POSTED' AND p.method <> 'RENEWAL' AND p.payment_date = :day"
                + typeFilter,
            p,
            Integer.class);
    return n == null ? 0 : n;
  }

  private AdminSummary.ActionItems actionItems(LocalDate today, LoanType type) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    String typeFilter = "";
    if (type != null) {
      typeFilter = " AND l.loan_type = :type";
      p.addValue("type", type.name());
    }
    Map<String, Object> m =
        jdbc.queryForMap(
            "SELECT (SELECT count(*) FROM loan_topups t JOIN loan_accounts l ON l.id = t.loan_id"
                + " WHERE t.status = 'REQUESTED'"
                + typeFilter
                + ") AS topups,"
                + " (SELECT count(*) FROM reversal_requests r JOIN payments x ON x.id = r.payment_id"
                + " JOIN loan_accounts l ON l.id = x.loan_id WHERE r.status = 'PENDING'"
                + typeFilter
                + ") AS reversals,"
                + " (SELECT count(*) FROM loan_accounts l WHERE l.status = 'ACTIVE'"
                + " AND l.ready_to_close"
                + typeFilter
                + ") AS ready",
            p);
    Optional<JobRunResponse> last = runs.latestFinished();
    return new AdminSummary.ActionItems(
        ((Number) m.get("topups")).intValue(),
        ((Number) m.get("reversals")).intValue(),
        ((Number) m.get("ready")).intValue(),
        last.map(JobRunResponse::businessDate).orElse(null),
        last.map(JobRunResponse::status).orElse(null),
        last.map(JobRunResponse::mismatchCount).orElse(null),
        runs.completedOn(today));
  }
}
