package com.theroyal.dashboard.service;

import com.theroyal.cash.dto.MyCashResponse;
import com.theroyal.cash.service.CashQueryService;
import com.theroyal.collection.dto.TodayResponse;
import com.theroyal.collection.service.CollectionQueryService;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.dashboard.dto.MyCollections;
import com.theroyal.dashboard.dto.MySummary;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ScopeGuard;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The caller's own dashboard (E-01) and collection summaries (E-09..E-12). Everything is derived
 * from the token: the caller's assignments and the receipts they recorded, never another user's.
 */
@Service
public class MyDashboardService {

  private static final List<String> METHODS = List.of("CASH", "UPI", "BANK_TRANSFER", "OTHER");

  private final CollectionQueryService collections;
  private final CashQueryService cash;
  private final LoanBook book;
  private final PerformanceService performance;
  private final ScopeGuard scope;
  private final NamedParameterJdbcTemplate jdbc;
  private final BusinessTime time;

  public MyDashboardService(
      CollectionQueryService collections,
      CashQueryService cash,
      LoanBook book,
      PerformanceService performance,
      ScopeGuard scope,
      NamedParameterJdbcTemplate jdbc,
      BusinessTime time) {
    this.collections = collections;
    this.cash = cash;
    this.book = book;
    this.performance = performance;
    this.scope = scope;
    this.jdbc = jdbc;
    this.time = time;
  }

  @Transactional(readOnly = true)
  public MySummary summary(AuthenticatedUser me) {
    LocalDate today = time.today();
    Long employeeId = scope.employeeIdOf(me).orElse(null);
    TodayResponse.Summary t = collections.today(me).summary();
    MySummary.Today todayBlock =
        new MySummary.Today(
            t.target(),
            t.collected(),
            Periods.percent(t.collected(), t.target()),
            t.remaining(),
            t.receipts(),
            t.toCollect(),
            t.done());
    int assigned = 0;
    LoanBook.Totals mine = null;
    if (employeeId != null) {
      Integer n =
          jdbc.queryForObject(
              "SELECT count(*) FROM employee_customer_assignments"
                  + " WHERE employee_id = :e AND valid_to IS NULL",
              new MapSqlParameterSource("e", employeeId),
              Integer.class);
      assigned = n == null ? 0 : n;
      mine = book.totals(today, null, employeeId);
    }
    MyCashResponse c = cash.mine(me);
    return new MySummary(
        today,
        assigned,
        mine == null ? 0 : mine.activeLoans(),
        todayBlock,
        new MySummary.Overdue(
            mine == null ? 0 : mine.overdueLoans(),
            mine == null ? LedgerFlows.money(null) : mine.overdue()),
        new MySummary.Cash(c.tracked(), c.inHand()));
  }

  /**
   * The caller's receipts for the day, week (Monday–Sunday), month or year containing {@code date}
   * (default today), up to today: by day, or by month for a year.
   */
  @Transactional(readOnly = true)
  public MyCollections collections(AuthenticatedUser me, Granularity g, LocalDate date) {
    LocalDate[] range = Periods.containing(g, date, time.today());
    LocalDate from = range[0];
    LocalDate to = range[1];
    Granularity inner = g == Granularity.YEAR ? Granularity.MONTH : Granularity.DAY;

    MapSqlParameterSource p =
        new MapSqlParameterSource("from", from).addValue("to", to).addValue("user", me.userId());
    Map<LocalDate, BigDecimal> amounts = new HashMap<>();
    Map<LocalDate, Integer> receipts = new HashMap<>();
    Map<String, BigDecimal> byMethod = new LinkedHashMap<>();
    METHODS.forEach(m -> byMethod.put(m, LedgerFlows.money(null)));
    jdbc.query(
        "SELECT date_trunc('"
            + inner.sqlUnit()
            + "', d::timestamp)::date AS bucket, method, sum(amount) AS amount,"
            + " sum(receipts) AS receipts FROM ("
            + " SELECT p.payment_date AS d, p.method, p.amount,"
            + " CASE WHEN p.status = 'POSTED' THEN 1 ELSE 0 END AS receipts"
            + " FROM payments p WHERE p.collected_by_user_id = :user AND p.method <> 'RENEWAL'"
            + " AND p.payment_date BETWEEN :from AND :to"
            + " UNION ALL"
            + " SELECT j.txn_date, p.method, -p.amount, 0"
            + " FROM payment_reversals r JOIN payments p ON p.id = r.payment_id"
            + " JOIN ledger_journals j ON j.id = r.journal_id"
            + " WHERE p.collected_by_user_id = :user AND p.method <> 'RENEWAL'"
            + " AND j.txn_date BETWEEN :from AND :to"
            + ") x GROUP BY 1, 2",
        p,
        rs -> {
          LocalDate key = rs.getObject("bucket", LocalDate.class);
          BigDecimal amount = LedgerFlows.money(rs.getBigDecimal("amount"));
          amounts.merge(key, amount, BigDecimal::add);
          receipts.merge(key, rs.getInt("receipts"), Integer::sum);
          byMethod.merge(rs.getString("method"), amount, BigDecimal::add);
        });
    List<MyCollections.Bucket> buckets = new ArrayList<>();
    BigDecimal collected = LedgerFlows.money(null);
    int count = 0;
    for (Periods.Bucket b : Periods.buckets(from, to, inner)) {
      BigDecimal a = amounts.getOrDefault(b.key(), LedgerFlows.money(null));
      int n = receipts.getOrDefault(b.key(), 0);
      buckets.add(new MyCollections.Bucket(b.start(), b.end(), a, n));
      collected = collected.add(a);
      count += n;
    }
    BigDecimal target =
        scope.employeeIdOf(me).map(e -> performance.target(e, from, to)).orElse(null);
    return new MyCollections(
        g.name(),
        from,
        to,
        collected,
        count,
        byMethod,
        target,
        Periods.percent(collected, target),
        buckets);
  }
}
