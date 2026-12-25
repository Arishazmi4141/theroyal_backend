package com.theroyal.report.service;

import static com.theroyal.report.service.ReportSupport.money;

import com.theroyal.dashboard.service.Granularity;
import com.theroyal.dashboard.service.LedgerFlows;
import com.theroyal.dashboard.service.LoanBook;
import com.theroyal.dashboard.service.Periods;
import com.theroyal.loan.calculation.LoanType;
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
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;

/**
 * Profit and loss (A-25) and cash flow (A-26), read from posted ledger lines by business date, so
 * both agree with the books and with the dashboard (spec §15, D-92). Income is cash basis with
 * principal first (OD-4): disbursements are not expenses and collections are not profit.
 */
@Component
class FinanceReports {

  private static final Set<String> ACCOUNTS = Set.of("BUSINESS", "BANK", "COLLECTORS");

  private static final String CASH = "(a.code IN ('1000', '1100') OR a.parent_code = '1010')";

  /** Cash movement per bucket by journal type; out-flows are returned as positive amounts. */
  private static final String CASH_BY_BUCKET =
      """
      SELECT date_trunc('{unit}', x.txn_date::timestamp)::date AS bucket,
             coalesce(sum(x.d) FILTER (WHERE x.txn_type IN ('COLLECTION', 'COLLECTION_REVERSAL')),
                      0) AS collections,
             coalesce(sum(x.d) FILTER (WHERE x.txn_type = 'CAPITAL_IN'), 0) AS capital,
             coalesce(-sum(x.d) FILTER (WHERE x.txn_type IN
                      ('DISBURSEMENT', 'DISBURSEMENT_REVERSAL', 'TOPUP_DISBURSEMENT',
                       'RENEWAL_SETTLEMENT')), 0)
                 AS disbursements,
             coalesce(-sum(x.d) FILTER (WHERE x.txn_type IN ('EXPENSE', 'EXPENSE_REVERSAL')), 0)
                 AS expenses,
             coalesce(-sum(x.d) FILTER (WHERE x.txn_type = 'DRAWING'), 0) AS drawings,
             coalesce(sum(x.d) FILTER (WHERE x.txn_type IN ('TRANSFER', 'CASH_HANDOVER')), 0)
                 AS transfers,
             coalesce(sum(x.d) FILTER (WHERE x.txn_type NOT IN
                      ('COLLECTION', 'COLLECTION_REVERSAL', 'CAPITAL_IN', 'DISBURSEMENT',
                       'DISBURSEMENT_REVERSAL', 'TOPUP_DISBURSEMENT', 'RENEWAL_SETTLEMENT', 'EXPENSE', 'EXPENSE_REVERSAL',
                       'DRAWING', 'TRANSFER', 'CASH_HANDOVER')), 0) AS other,
             coalesce(sum(x.d), 0) AS net
        FROM (SELECT j.txn_date, j.txn_type, e.debit - e.credit AS d
                FROM ledger_entries e
                JOIN ledger_journals j ON j.id = e.journal_id
                JOIN ledger_accounts a ON a.id = e.account_id
               WHERE {accounts} AND j.txn_date BETWEEN :from AND :to) x
       GROUP BY 1
      """;

  private static final String[] FLOW_KEYS = {
    "collections", "capital", "disbursements", "expenses", "drawings", "transfers", "other"
  };

  private final NamedParameterJdbcTemplate jdbc;
  private final LedgerFlows flows;
  private final LoanBook book;

  FinanceReports(NamedParameterJdbcTemplate jdbc, LedgerFlows flows, LoanBook book) {
    this.jdbc = jdbc;
    this.flows = flows;
    this.book = book;
  }

  /** The statement for the period, optionally beside the previous comparable period. */
  Report profitLoss(ReportParams params, LocalDate today, OffsetDateTime now) {
    LocalDate[] range = Periods.resolve(params.from(), params.to(), today);
    boolean compare = params.compare();
    LocalDate[] prev = compare ? previous(range[0], range[1]) : range;
    LedgerFlows.Flows cur = flows.total(range[0], range[1], null);
    LedgerFlows.Flows old = flows.total(prev[0], prev[1], null);

    List<ReportRow> rows = new ArrayList<>();
    rows.add(section("Income"));
    BigDecimal[] income = {money(null), money(null)};
    line(rows, "Interest income (cash)", cur.interest(), old.interest(), compare, income);
    line(
        rows,
        "Interest realised by renewal (non-cash)",
        cur.renewalInterest(),
        old.renewalInterest(),
        compare,
        income);
    line(rows, "Recovery after write-off", cur.recoveries(), old.recoveries(), compare, income);
    rows.add(total("Total income", income[0], income[1], compare));

    rows.add(section("Expenses"));
    BigDecimal[] expenses = {money(null), money(null)};
    for (Category c : categories(range, prev)) {
      line(rows, c.name(), c.current(), c.previous(), compare, expenses);
    }
    line(rows, "Write-offs", cur.writeOffs(), old.writeOffs(), compare, expenses);
    rows.add(total("Total expenses", expenses[0], expenses[1], compare));
    BigDecimal profit = income[0].subtract(expenses[0]);
    rows.add(total("Net realised profit", profit, income[1].subtract(expenses[1]), compare));

    rows.add(section("Contribution by loan type"));
    BigDecimal[] ignored = {money(null), money(null)};
    for (LoanType type : LoanType.values()) {
      line(
          rows,
          ReportSupport.label(type),
          flows.total(range[0], range[1], type).contribution(),
          flows.total(prev[0], prev[1], type).contribution(),
          compare,
          ignored);
    }

    List<ReportColumn> columns = new ArrayList<>();
    columns.add(ReportColumn.text("item", "Item"));
    columns.add(ReportColumn.money("current", period(range)));
    if (compare) {
      columns.add(ReportColumn.money("previous", period(prev)));
      columns.add(ReportColumn.money("change", "Change"));
    }
    List<FilterValue> filters = new ArrayList<>();
    if (compare) {
      filters.add(new FilterValue("Compared with", period(prev)));
    }

    LedgerFlows.Flows toDate = flows.total(null, today, null);
    BigDecimal realisedToDate = toDate.contribution().subtract(toDate.expenses());
    LoanBook.Totals live = book.totals(today, null, null);
    return new Report(
        ReportType.PROFIT_LOSS.code(),
        ReportType.PROFIT_LOSS.title(),
        range[0],
        range[1],
        filters,
        List.of(
            new SummaryItem("Net realised profit", profit, ColumnKind.MONEY),
            new SummaryItem("Realised profit to date", realisedToDate, ColumnKind.MONEY),
            new SummaryItem(
                "Interest still due on current loans", live.interestCurrent(), ColumnKind.MONEY),
            new SummaryItem(
                "Estimated profit", realisedToDate.add(live.interestCurrent()), ColumnKind.MONEY),
            new SummaryItem("Interest at risk", live.interestAtRisk(), ColumnKind.MONEY)),
        columns,
        rows,
        null,
        List.of(
            "Collections recover a loan's principal first; interest counts as income only after"
                + " the principal is fully recovered (cash basis). Disbursements are not expenses"
                + " and collections are not profit.",
            "Contribution by loan type = interest + recoveries − write-offs of that type;"
                + " expenses belong to no loan type.",
            "The figures under the period are as of today: estimated profit = realised profit to"
                + " date + interest still due on loans that are not in arrears.",
            "Expected interest is not guaranteed until collected."),
        now,
        false);
  }

  /** Opening balance, movements by kind and closing balance of cash and bank, per bucket. */
  Report cashFlow(ReportParams params, LocalDate today, OffsetDateTime now) {
    LocalDate[] range = Periods.resolve(params.from(), params.to(), today);
    Granularity g = params.granularity() == null ? Granularity.DAY : params.granularity();
    String account = ReportSupport.oneOf(params.account(), "account", ACCOUNTS);
    String accounts =
        account == null
            ? CASH
            : switch (account) {
              case "BUSINESS" -> "a.code = '1000'";
              case "BANK" -> "a.code = '1100'";
              default -> "a.parent_code = '1010'";
            };
    List<FilterValue> filters = new ArrayList<>();
    filters.add(new FilterValue("Granularity", ReportSupport.words(g.name())));
    filters.add(
        new FilterValue(
            "Accounts",
            account == null
                ? "Business cash, bank / UPI and collectors' cash"
                : switch (account) {
                  case "BUSINESS" -> "Business cash";
                  case "BANK" -> "Bank / UPI";
                  default -> "Collectors' cash in hand";
                }));
    MapSqlParameterSource p = new MapSqlParameterSource("from", range[0]).addValue("to", range[1]);
    BigDecimal opening =
        money(
            jdbc.queryForObject(
                "SELECT coalesce(sum(e.debit - e.credit), 0) FROM ledger_entries e"
                    + " JOIN ledger_journals j ON j.id = e.journal_id"
                    + " JOIN ledger_accounts a ON a.id = e.account_id WHERE "
                    + accounts
                    + " AND j.txn_date < :from",
                p,
                BigDecimal.class));
    Map<LocalDate, Map<String, BigDecimal>> found = new HashMap<>();
    jdbc.query(
        CASH_BY_BUCKET.replace("{unit}", g.sqlUnit()).replace("{accounts}", accounts),
        p,
        rs -> {
          Map<String, BigDecimal> v = new HashMap<>();
          for (String key : FLOW_KEYS) {
            v.put(key, money(rs, key));
          }
          v.put("net", money(rs, "net"));
          found.put(rs.getObject("bucket", LocalDate.class), v);
        });

    List<ReportRow> rows = new ArrayList<>();
    Map<String, BigDecimal> sums = new HashMap<>();
    BigDecimal balance = opening;
    for (Periods.Bucket b : Periods.buckets(range[0], range[1], g)) {
      Map<String, BigDecimal> v = found.getOrDefault(b.key(), Map.of());
      ReportRow.Builder row = ReportRow.line().put("from", b.start());
      if (g != Granularity.DAY) {
        row.put("to", b.end());
      }
      row.put("opening", balance);
      for (String key : FLOW_KEYS) {
        BigDecimal amount = v.getOrDefault(key, money(null));
        sums.merge(key, amount, BigDecimal::add);
        row.put(key, amount);
      }
      balance = balance.add(v.getOrDefault("net", money(null)));
      rows.add(row.put("closing", balance).build());
    }
    ReportRow.Builder totals = ReportRow.total().put("opening", opening);
    for (String key : FLOW_KEYS) {
      totals.put(key, sums.getOrDefault(key, money(null)));
    }
    totals.put("closing", balance);

    List<ReportColumn> columns = new ArrayList<>();
    if (g == Granularity.DAY) {
      columns.add(ReportColumn.date("from", "Date"));
    } else {
      columns.add(ReportColumn.date("from", "From"));
      columns.add(ReportColumn.date("to", "To"));
    }
    columns.add(ReportColumn.money("opening", "Opening"));
    columns.add(ReportColumn.money("collections", "Collections in"));
    columns.add(ReportColumn.money("capital", "Capital in"));
    columns.add(ReportColumn.money("disbursements", "Disbursed out"));
    columns.add(ReportColumn.money("expenses", "Expenses out"));
    columns.add(ReportColumn.money("drawings", "Drawings out"));
    columns.add(ReportColumn.money("transfers", "Transfers"));
    columns.add(ReportColumn.money("other", "Other"));
    columns.add(ReportColumn.money("closing", "Closing"));
    return new Report(
        ReportType.CASH_FLOW.code(),
        ReportType.CASH_FLOW.title(),
        range[0],
        range[1],
        filters,
        List.of(
            new SummaryItem("Opening balance", opening, ColumnKind.MONEY),
            new SummaryItem("Net change", balance.subtract(opening), ColumnKind.MONEY),
            new SummaryItem("Closing balance", balance, ColumnKind.MONEY)),
        columns,
        rows,
        totals.build(),
        List.of(
            "Closing = opening + collections + capital − disbursements − expenses − drawings +"
                + " transfers + other. Out-flows are shown as positive amounts.",
            "Collections are net of reversals; expenses net of expense reversals. Transfers and"
                + " handovers move money between these accounts, so they net to zero over all"
                + " of them."),
        now,
        true);
  }

  /**
   * The period to compare with: the same number of whole months before a whole-month period; the
   * same days of the previous month for a month-to-date period; otherwise the same number of days
   * immediately before.
   */
  static LocalDate[] previous(LocalDate from, LocalDate to) {
    boolean startsMonth = from.getDayOfMonth() == 1;
    if (startsMonth && to.getDayOfMonth() == to.lengthOfMonth()) {
      long months = ChronoUnit.MONTHS.between(from, to.plusDays(1));
      return new LocalDate[] {from.minusMonths(months), from.minusDays(1)};
    }
    if (startsMonth && from.getYear() == to.getYear() && from.getMonth() == to.getMonth()) {
      LocalDate start = from.minusMonths(1);
      int day = Math.min(to.getDayOfMonth(), start.lengthOfMonth());
      return new LocalDate[] {start, start.withDayOfMonth(day)};
    }
    long days = ChronoUnit.DAYS.between(from, to) + 1;
    return new LocalDate[] {from.minusDays(days), from.minusDays(1)};
  }

  /** An expense category's amounts in the two periods. */
  private record Category(String name, BigDecimal current, BigDecimal previous) {}

  /** Categories with an amount in either period, by account code. */
  private List<Category> categories(LocalDate[] cur, LocalDate[] prev) {
    MapSqlParameterSource p =
        new MapSqlParameterSource("from", cur[0])
            .addValue("to", cur[1])
            .addValue("pfrom", prev[0])
            .addValue("pto", prev[1]);
    return jdbc.query(
        """
        SELECT a.code, coalesce(c.name, a.name) AS name,
               coalesce(sum(e.debit - e.credit)
                        FILTER (WHERE j.txn_date BETWEEN :from AND :to), 0) AS cur,
               coalesce(sum(e.debit - e.credit)
                        FILTER (WHERE j.txn_date BETWEEN :pfrom AND :pto), 0) AS prev
          FROM ledger_entries e
          JOIN ledger_journals j ON j.id = e.journal_id
          JOIN ledger_accounts a ON a.id = e.account_id
          LEFT JOIN expense_categories c ON c.ledger_account_id = a.id
         WHERE a.parent_code = '5000'
           AND (j.txn_date BETWEEN :from AND :to OR j.txn_date BETWEEN :pfrom AND :pto)
         GROUP BY a.code, coalesce(c.name, a.name)
        HAVING sum(e.debit - e.credit) FILTER (WHERE j.txn_date BETWEEN :from AND :to) <> 0
            OR sum(e.debit - e.credit) FILTER (WHERE j.txn_date BETWEEN :pfrom AND :pto) <> 0
         ORDER BY a.code
        """,
        p,
        (rs, i) -> new Category(rs.getString("name"), money(rs, "cur"), money(rs, "prev")));
  }

  private static void line(
      List<ReportRow> rows,
      String item,
      BigDecimal current,
      BigDecimal previous,
      boolean compare,
      BigDecimal[] sum) {
    sum[0] = sum[0].add(current);
    sum[1] = sum[1].add(previous);
    rows.add(amounts(ReportRow.line(), item, current, previous, compare));
  }

  private static ReportRow total(
      String item, BigDecimal current, BigDecimal previous, boolean compare) {
    return amounts(ReportRow.total(), item, current, previous, compare);
  }

  private static ReportRow amounts(
      ReportRow.Builder row,
      String item,
      BigDecimal current,
      BigDecimal previous,
      boolean compare) {
    row.put("item", item).put("current", current);
    if (compare) {
      row.put("previous", previous).put("change", current.subtract(previous));
    }
    return row.build();
  }

  private static ReportRow section(String title) {
    return ReportRow.section().put("item", title).build();
  }

  private static String period(LocalDate[] range) {
    return ReportSupport.formatDate(range[0]) + " to " + ReportSupport.formatDate(range[1]);
  }
}
