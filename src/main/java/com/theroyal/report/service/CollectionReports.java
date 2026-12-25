package com.theroyal.report.service;

import static com.theroyal.report.service.ReportSupport.money;

import com.theroyal.dashboard.dto.EmployeePerformance;
import com.theroyal.dashboard.service.Granularity;
import com.theroyal.dashboard.service.PerformanceService;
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
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Collection reports: business collections by period (A-26), collector collections against target
 * (A-26, Q-21 default) and the caller's own collections (E-09..E-12). Receipts count on their
 * payment date, reversals on the day they were posted, so "net collected" equals the cash the
 * ledger shows for collections; renewal settlements are not collections.
 */
@Component
class CollectionReports {

  private static final String[] METHODS = {"CASH", "UPI", "BANK_TRANSFER", "OTHER"};
  private static final String[] METHOD_KEYS = {"cash", "upi", "bank", "other"};
  private static final String[] METHOD_LABELS = {"Cash", "UPI", "Bank transfer", "Other"};

  /** Receipts and reversals in [from, to] per bucket; {filter} narrows payments ({@code p}). */
  private static final String BY_BUCKET =
      """
      SELECT date_trunc('{unit}', x.d::timestamp)::date AS bucket,
             count(*) FILTER (WHERE x.kind = 'P') AS receipts,
             coalesce(sum(x.amount) FILTER (WHERE x.kind = 'P' AND x.method = 'CASH'), 0) AS cash,
             coalesce(sum(x.amount) FILTER (WHERE x.kind = 'P' AND x.method = 'UPI'), 0) AS upi,
             coalesce(sum(x.amount) FILTER (WHERE x.kind = 'P' AND x.method = 'BANK_TRANSFER'), 0)
                 AS bank,
             coalesce(sum(x.amount) FILTER (WHERE x.kind = 'P' AND x.method = 'OTHER'), 0)
                 AS other,
             coalesce(sum(x.amount) FILTER (WHERE x.kind = 'P'), 0) AS gross,
             coalesce(sum(x.amount) FILTER (WHERE x.kind = 'R'), 0) AS reversed
        FROM (SELECT p.payment_date AS d, 'P' AS kind, p.method, p.amount
                FROM payments p
                JOIN loan_accounts l ON l.id = p.loan_id
               WHERE p.method <> 'RENEWAL' AND p.payment_date BETWEEN :from AND :to {filter}
              UNION ALL
              SELECT j.txn_date, 'R', p.method, p.amount
                FROM payment_reversals r
                JOIN payments p ON p.id = r.payment_id
                JOIN ledger_journals j ON j.id = r.journal_id
                JOIN loan_accounts l ON l.id = p.loan_id
               WHERE p.method <> 'RENEWAL' AND j.txn_date BETWEEN :from AND :to {filter}) x
       GROUP BY 1
      """;

  private final NamedParameterJdbcTemplate jdbc;
  private final PerformanceService performance;
  private final ReportLookups lookups;

  CollectionReports(
      NamedParameterJdbcTemplate jdbc, PerformanceService performance, ReportLookups lookups) {
    this.jdbc = jdbc;
    this.performance = performance;
    this.lookups = lookups;
  }

  /** Daily, weekly, monthly or yearly collections (one row per bucket, empty ones included). */
  Report collections(ReportParams params, LocalDate today, OffsetDateTime now) {
    LocalDate[] range = Periods.resolve(params.from(), params.to(), today);
    Granularity g = params.granularity() == null ? Granularity.DAY : params.granularity();
    List<FilterValue> filters = new ArrayList<>();
    filters.add(new FilterValue("Granularity", ReportSupport.words(g.name())));
    ReportSupport.addLoanType(filters, params.loanType());
    MapSqlParameterSource p = new MapSqlParameterSource();
    StringBuilder filter = new StringBuilder();
    if (params.loanType() != null) {
      filter.append(" AND l.loan_type = :type");
      p.addValue("type", params.loanType().name());
    }
    if (params.employeeId() != null) {
      ReportLookups.EmployeeRef e = lookups.employee(params.employeeId());
      filter.append(" AND p.collector_employee_id = :employee");
      p.addValue("employee", e.id());
      filters.add(new FilterValue("Collector", e.display()));
    }
    Buckets b = buckets(range[0], range[1], g, filter.toString(), p);
    return new Report(
        ReportType.COLLECTIONS.code(),
        ReportSupport.words(g == Granularity.DAY ? "DAILY" : g.name() + "LY") + " collections",
        range[0],
        range[1],
        filters,
        List.of(
            new SummaryItem("Net collected", b.net(), ColumnKind.MONEY),
            new SummaryItem("Receipts", b.receipts(), ColumnKind.COUNT),
            new SummaryItem("Reversed", b.reversed(), ColumnKind.MONEY)),
        bucketColumns(g),
        b.rows(),
        b.totals(),
        List.of(
            "Receipts count on their payment date and reversals on the day they were posted.",
            "Renewal settlements are not collections and are left out."),
        now,
        true);
  }

  /** Each collector's target, collections and cash for the period (spec §15, D-95). */
  Report employeeCollections(ReportParams params, LocalDate today, OffsetDateTime now) {
    LocalDate[] range = Periods.resolve(params.from(), params.to(), today);
    EmployeePerformance perf = performance.performance(range[0], range[1]);
    Map<UUID, BigDecimal> handed = new HashMap<>();
    jdbc.query(
        """
        SELECT emp.public_id, sum(e.credit - e.debit) AS handed
          FROM ledger_entries e
          JOIN ledger_journals j ON j.id = e.journal_id
          JOIN ledger_accounts a ON a.id = e.account_id
          JOIN employees emp ON emp.id = a.employee_id
         WHERE j.txn_type = 'CASH_HANDOVER' AND j.txn_date BETWEEN :from AND :to
         GROUP BY emp.public_id
        """,
        new MapSqlParameterSource("from", range[0]).addValue("to", range[1]),
        rs -> {
          handed.put(rs.getObject("public_id", UUID.class), money(rs, "handed"));
        });
    List<ReportRow> rows = new ArrayList<>();
    BigDecimal handedTotal = money(null);
    for (EmployeePerformance.Row r : perf.rows()) {
      BigDecimal h = handed.getOrDefault(r.employeeId(), money(null));
      handedTotal = handedTotal.add(h);
      rows.add(
          employeeRow(r)
              .put("code", r.employeeCode())
              .put("name", r.fullName())
              .put("status", ReportSupport.words(r.status()))
              .put("handedOver", h)
              .build());
    }
    ReportRow totals = employeeRow(perf.totals()).put("handedOver", handedTotal).build();
    return new Report(
        ReportType.EMPLOYEE_COLLECTIONS.code(),
        ReportType.EMPLOYEE_COLLECTIONS.title(),
        range[0],
        range[1],
        List.of(),
        List.of(
            new SummaryItem("Collected by collectors", perf.totals().collected(), ColumnKind.MONEY),
            new SummaryItem("Collected by the office", perf.officeCollected(), ColumnKind.MONEY),
            new SummaryItem("Office receipts", perf.officeReceipts(), ColumnKind.COUNT)),
        List.of(
            ReportColumn.text("code", "Code"),
            ReportColumn.text("name", "Employee"),
            ReportColumn.text("status", "Status"),
            ReportColumn.count("customers", "Customers"),
            ReportColumn.money("target", "Target"),
            ReportColumn.money("collected", "Collected"),
            ReportColumn.percent("efficiency", "Efficiency"),
            ReportColumn.count("receipts", "Receipts"),
            ReportColumn.money("handedOver", "Handed over"),
            ReportColumn.money("inHand", "In hand now")),
        rows,
        totals,
        List.of(
            "Target: installments due in the period on the daily loans of the customers assigned"
                + " to the collector on each due date.",
            "Collected: the collector's receipts, net of reversals posted in the period.",
            "In hand now: cash collected and not yet handed over, as of now."),
        now,
        true);
  }

  /**
   * The caller's own collections for the day, week, month or year containing {@code date}: their
   * receipts for a day, else one row per day (per month for a year).
   */
  Report mine(
      long userId,
      Long employeeId,
      Granularity g,
      LocalDate date,
      LocalDate today,
      OffsetDateTime now) {
    LocalDate[] range = Periods.containing(g, date, today);
    Granularity inner = g == Granularity.YEAR ? Granularity.MONTH : Granularity.DAY;
    MapSqlParameterSource p = new MapSqlParameterSource("user", userId);
    Buckets b = buckets(range[0], range[1], inner, " AND p.collected_by_user_id = :user", p);
    List<SummaryItem> summary = new ArrayList<>();
    summary.add(new SummaryItem("Net collected", b.net(), ColumnKind.MONEY));
    summary.add(new SummaryItem("Receipts", b.receipts(), ColumnKind.COUNT));
    if (employeeId != null) {
      BigDecimal target = performance.target(employeeId, range[0], range[1]);
      summary.add(new SummaryItem("Target", target, ColumnKind.MONEY));
      summary.add(
          new SummaryItem("Efficiency", Periods.percent(b.net(), target), ColumnKind.PERCENT));
    }
    List<FilterValue> filters = List.of(new FilterValue("Collector", lookups.userName(userId)));
    String title =
        "My "
            + (g == Granularity.DAY ? "daily" : g.name().toLowerCase(Locale.ROOT) + "ly")
            + " collections";
    if (g != Granularity.DAY) {
      return new Report(
          ReportType.MY_COLLECTIONS.code(),
          title,
          range[0],
          range[1],
          filters,
          summary,
          bucketColumns(inner),
          b.rows(),
          b.totals(),
          List.of("Reversals count on the day they were posted."),
          now,
          true);
    }
    List<ReportRow> rows =
        jdbc.query(
            """
            SELECT p.receipt_number, p.posted_at, c.full_name AS customer, l.loan_number,
                   p.method, p.amount, p.status
              FROM payments p
              JOIN customers c ON c.id = p.customer_id
              JOIN loan_accounts l ON l.id = p.loan_id
             WHERE p.collected_by_user_id = :user AND p.method <> 'RENEWAL'
               AND p.payment_date = :day
             ORDER BY p.posted_at, p.id
            """,
            new MapSqlParameterSource("user", userId).addValue("day", range[0]),
            (rs, i) ->
                ReportRow.line()
                    .put("receipt", rs.getString("receipt_number"))
                    .put("recordedAt", ReportSupport.ist(rs, "posted_at"))
                    .put("customer", rs.getString("customer"))
                    .put("loan", rs.getString("loan_number"))
                    .put("method", ReportSupport.words(rs.getString("method")))
                    .put("amount", money(rs, "amount"))
                    .put("status", ReportSupport.words(rs.getString("status")))
                    .build());
    BigDecimal posted =
        rows.stream()
            .filter(r -> "Posted".equals(r.get("status")))
            .map(r -> (BigDecimal) r.get("amount"))
            .reduce(money(null), BigDecimal::add);
    return new Report(
        ReportType.MY_COLLECTIONS.code(),
        title,
        range[0],
        range[1],
        filters,
        summary,
        List.of(
            ReportColumn.text("receipt", "Receipt"),
            ReportColumn.dateTime("recordedAt", "Recorded at"),
            ReportColumn.text("customer", "Customer"),
            ReportColumn.text("loan", "Loan"),
            ReportColumn.text("method", "Method"),
            ReportColumn.money("amount", "Amount"),
            ReportColumn.text("status", "Status")),
        rows,
        ReportRow.total().put("receipt", "Total posted").put("amount", posted).build(),
        List.of("Net collected also deducts reversals posted today of receipts from earlier days."),
        now,
        true);
  }

  private static ReportRow.Builder employeeRow(EmployeePerformance.Row r) {
    return ReportRow.line()
        .put("customers", r.assignedCustomers())
        .put("target", r.target())
        .put("collected", r.collected())
        .put("efficiency", r.efficiency())
        .put("receipts", r.receipts())
        .put("inHand", r.cashInHand());
  }

  private static List<ReportColumn> bucketColumns(Granularity g) {
    List<ReportColumn> columns = new ArrayList<>();
    if (g == Granularity.DAY) {
      columns.add(ReportColumn.date("from", "Date"));
    } else {
      columns.add(ReportColumn.date("from", "From"));
      columns.add(ReportColumn.date("to", "To"));
    }
    columns.add(ReportColumn.count("receipts", "Receipts"));
    for (int i = 0; i < METHODS.length; i++) {
      columns.add(ReportColumn.money(METHOD_KEYS[i], METHOD_LABELS[i]));
    }
    columns.add(ReportColumn.money("gross", "Collected"));
    columns.add(ReportColumn.money("reversed", "Reversed"));
    columns.add(ReportColumn.money("net", "Net collected"));
    return columns;
  }

  /** Rows per bucket with totals. */
  private record Buckets(
      List<ReportRow> rows, ReportRow totals, BigDecimal net, int receipts, BigDecimal reversed) {}

  private Buckets buckets(
      LocalDate from, LocalDate to, Granularity g, String filter, MapSqlParameterSource p) {
    p.addValue("from", from).addValue("to", to);
    Map<LocalDate, Map<String, Object>> found = new HashMap<>();
    jdbc.query(
        BY_BUCKET.replace("{unit}", g.sqlUnit()).replace("{filter}", filter),
        p,
        rs -> {
          Map<String, Object> v = new HashMap<>();
          v.put("receipts", rs.getInt("receipts"));
          for (String key : METHOD_KEYS) {
            v.put(key, money(rs, key));
          }
          v.put("gross", money(rs, "gross"));
          v.put("reversed", money(rs, "reversed"));
          found.put(rs.getObject("bucket", LocalDate.class), v);
        });
    List<ReportRow> rows = new ArrayList<>();
    Map<String, BigDecimal> sums = new HashMap<>();
    int receipts = 0;
    for (Periods.Bucket bucket : Periods.buckets(from, to, g)) {
      Map<String, Object> v = found.getOrDefault(bucket.key(), Map.of());
      ReportRow.Builder row = ReportRow.line().put("from", bucket.start());
      if (g != Granularity.DAY) {
        row.put("to", bucket.end());
      }
      int n = (Integer) v.getOrDefault("receipts", 0);
      receipts += n;
      row.put("receipts", n);
      for (String key : new String[] {"cash", "upi", "bank", "other", "gross", "reversed"}) {
        BigDecimal amount = (BigDecimal) v.getOrDefault(key, money(null));
        sums.merge(key, amount, BigDecimal::add);
        row.put(key, amount);
      }
      BigDecimal net =
          ((BigDecimal) v.getOrDefault("gross", money(null)))
              .subtract((BigDecimal) v.getOrDefault("reversed", money(null)));
      sums.merge("net", net, BigDecimal::add);
      rows.add(row.put("net", net).build());
    }
    ReportRow.Builder totals = ReportRow.total().put("receipts", receipts);
    for (String key : new String[] {"cash", "upi", "bank", "other", "gross", "reversed", "net"}) {
      totals.put(key, sums.getOrDefault(key, money(null)));
    }
    return new Buckets(
        rows,
        totals.build(),
        sums.getOrDefault("net", money(null)),
        receipts,
        sums.getOrDefault("reversed", money(null)));
  }
}
