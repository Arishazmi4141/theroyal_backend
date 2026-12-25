package com.theroyal.dashboard.service;

import com.theroyal.loan.calculation.LoanType;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * Money flows read from the ledger (spec §15): every figure is a sum of posted journal lines by
 * business date, so a reversal nets in the period it is posted and the dashboard always agrees with
 * the books. A loan type filter keeps the lines of that type's loans (a line's own loan, else its
 * journal's loan); lines of no loan (expenses, capital) then drop out.
 */
@Component
public class LedgerFlows {

  /**
   * Sums for one period or bucket.
   *
   * @param disbursed cash out on DISBURSEMENT, TOPUP_DISBURSEMENT and RENEWAL_SETTLEMENT, less cash
   *     back on DISBURSEMENT_REVERSAL (a cancelled loan, OD-7)
   * @param lent principal debited to 1200 by those journals, less what reversals credit back
   * @param received cash in on collections, net of reversals
   * @param principal 1200 recovered by collections, net of reversals
   * @param interest 4000 recognised by collections, net of reversals
   * @param renewalInterest 4000 recognised by carry-forward renewals (non-cash)
   * @param receivableChange net change of 1200 (all journal types), for the outstanding trend
   */
  public record Flows(
      BigDecimal disbursed,
      BigDecimal lent,
      BigDecimal received,
      BigDecimal principal,
      BigDecimal interest,
      BigDecimal renewalInterest,
      BigDecimal recoveries,
      BigDecimal writeOffs,
      BigDecimal expenses,
      BigDecimal receivableChange) {

    public static final Flows ZERO = new Flows(z(), z(), z(), z(), z(), z(), z(), z(), z(), z());

    /** Interest (cash + renewal) + recoveries − write-offs. */
    public BigDecimal contribution() {
      return interest.add(renewalInterest).add(recoveries).subtract(writeOffs);
    }

    private static BigDecimal z() {
      return BigDecimal.ZERO.setScale(2);
    }
  }

  private static final String CASH = "(a.code IN ('1000', '1100') OR a.parent_code = '1010')";

  /** Lending journals plus the reversals of cancelled loans' disbursements. */
  private static final String LENDING =
      "j.txn_type IN ('DISBURSEMENT', 'DISBURSEMENT_REVERSAL', 'TOPUP_DISBURSEMENT',"
          + " 'RENEWAL_SETTLEMENT')";

  private static final String REVERSAL = "j.txn_type = 'DISBURSEMENT_REVERSAL'";
  private static final String COLLECTING = "j.txn_type IN ('COLLECTION', 'COLLECTION_REVERSAL')";

  private final NamedParameterJdbcTemplate jdbc;

  public LedgerFlows(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** Totals for [from, to]; either bound may be null (open). */
  @Transactional(readOnly = true)
  public Flows total(LocalDate from, LocalDate to, LoanType type) {
    return query(from, to, type, null).getOrDefault(null, Flows.ZERO);
  }

  /**
   * All-time totals of one customer's loans of the given types (A-04 profile). Only lines of those
   * loans count, so expenses and capital are always zero here.
   */
  @Transactional(readOnly = true)
  public Flows customerTotal(long customerId, Set<LoanType> types) {
    MapSqlParameterSource p =
        new MapSqlParameterSource("customer", customerId)
            .addValue("types", types.stream().map(Enum::name).toList());
    return query(
            p,
            " JOIN loan_accounts l ON l.id = coalesce(e.loan_id, j.loan_id)",
            " WHERE l.customer_id = :customer AND l.loan_type IN (:types)",
            "NULL::date")
        .getOrDefault(null, Flows.ZERO);
  }

  /** Principal still owed (balance of 1200) on one customer's loans of the given types. */
  @Transactional(readOnly = true)
  public BigDecimal customerReceivable(long customerId, Set<LoanType> types) {
    MapSqlParameterSource p =
        new MapSqlParameterSource("customer", customerId)
            .addValue("types", types.stream().map(Enum::name).toList());
    return money(
        jdbc.queryForObject(
            "SELECT coalesce(sum(e.debit - e.credit), 0) FROM ledger_entries e"
                + " JOIN ledger_journals j ON j.id = e.journal_id"
                + " JOIN ledger_accounts a ON a.id = e.account_id"
                + " JOIN loan_accounts l ON l.id = coalesce(e.loan_id, j.loan_id)"
                + " WHERE a.code = '1200' AND l.customer_id = :customer"
                + " AND l.loan_type IN (:types)",
            p,
            BigDecimal.class));
  }

  /** Flows per bucket, keyed by the bucket's first day (untrimmed); empty buckets are absent. */
  @Transactional(readOnly = true)
  public Map<LocalDate, Flows> byBucket(
      LocalDate from, LocalDate to, LoanType type, Granularity g) {
    return query(from, to, type, g);
  }

  /** Balance of 1200 (principal owed) before {@code day}, for the selected loans. */
  @Transactional(readOnly = true)
  public BigDecimal receivableBefore(LocalDate day, LoanType type) {
    MapSqlParameterSource p = new MapSqlParameterSource("day", day);
    String sql =
        "SELECT coalesce(sum(e.debit - e.credit), 0) FROM ledger_entries e"
            + " JOIN ledger_journals j ON j.id = e.journal_id"
            + " JOIN ledger_accounts a ON a.id = e.account_id"
            + loanJoin(type, p)
            + " WHERE a.code = '1200' AND j.txn_date < :day"
            + loanWhere(type);
    return money(jdbc.queryForObject(sql, p, BigDecimal.class));
  }

  private Map<LocalDate, Flows> query(LocalDate from, LocalDate to, LoanType type, Granularity g) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    String bucket =
        g == null ? "NULL::date" : "date_trunc('" + g.sqlUnit() + "', j.txn_date::timestamp)::date";
    StringBuilder where = new StringBuilder(" WHERE true");
    if (from != null) {
      where.append(" AND j.txn_date >= :from");
      p.addValue("from", from);
    }
    if (to != null) {
      where.append(" AND j.txn_date <= :to");
      p.addValue("to", to);
    }
    return query(p, loanJoin(type, p), where + loanWhere(type), bucket);
  }

  /**
   * The flow sums grouped by {@code bucket}, over the lines {@code join} and {@code where} keep.
   */
  private Map<LocalDate, Flows> query(
      MapSqlParameterSource p, String join, String where, String bucket) {
    String sql =
        "SELECT "
            + bucket
            + " AS bucket,"
            + sum(
                "CASE WHEN " + REVERSAL + " THEN -e.debit ELSE e.credit END",
                LENDING + " AND " + CASH,
                "disbursed")
            + sum(
                "CASE WHEN " + REVERSAL + " THEN -e.credit ELSE e.debit END",
                LENDING + " AND a.code = '1200'",
                "lent")
            + sum("e.debit - e.credit", COLLECTING + " AND " + CASH, "received")
            + sum("e.credit - e.debit", COLLECTING + " AND a.code = '1200'", "principal")
            + sum("e.credit - e.debit", COLLECTING + " AND a.code = '4000'", "interest")
            + sum(
                "e.credit - e.debit",
                "j.txn_type = 'RENEWAL_SETTLEMENT' AND a.code = '4000'",
                "renewal_interest")
            + sum("e.credit - e.debit", "a.code = '4200'", "recoveries")
            + sum("e.debit - e.credit", "a.code = '5100'", "write_offs")
            + sum("e.debit - e.credit", "a.parent_code = '5000'", "expenses")
            + " coalesce(sum(e.debit - e.credit) FILTER (WHERE a.code = '1200'), 0)"
            + " AS receivable_change"
            + " FROM ledger_entries e"
            + " JOIN ledger_journals j ON j.id = e.journal_id"
            + " JOIN ledger_accounts a ON a.id = e.account_id"
            + join
            + where
            + " GROUP BY 1";
    Map<LocalDate, Flows> out = new HashMap<>();
    jdbc.query(
        sql,
        p,
        rs -> {
          out.put(rs.getObject("bucket", LocalDate.class), flows(rs));
        });
    return out;
  }

  private static String sum(String expression, String filter, String alias) {
    return " coalesce(sum(" + expression + ") FILTER (WHERE " + filter + "), 0) AS " + alias + ",";
  }

  private static String loanJoin(LoanType type, MapSqlParameterSource p) {
    if (type == null) {
      return "";
    }
    p.addValue("type", type.name());
    return " JOIN loan_accounts l ON l.id = coalesce(e.loan_id, j.loan_id)";
  }

  private static String loanWhere(LoanType type) {
    return type == null ? "" : " AND l.loan_type = :type";
  }

  private static Flows flows(ResultSet rs) throws SQLException {
    return new Flows(
        money(rs.getBigDecimal("disbursed")),
        money(rs.getBigDecimal("lent")),
        money(rs.getBigDecimal("received")),
        money(rs.getBigDecimal("principal")),
        money(rs.getBigDecimal("interest")),
        money(rs.getBigDecimal("renewal_interest")),
        money(rs.getBigDecimal("recoveries")),
        money(rs.getBigDecimal("write_offs")),
        money(rs.getBigDecimal("expenses")),
        money(rs.getBigDecimal("receivable_change")));
  }

  static BigDecimal money(BigDecimal value) {
    return value == null ? BigDecimal.ZERO.setScale(2) : value.setScale(2);
  }
}
