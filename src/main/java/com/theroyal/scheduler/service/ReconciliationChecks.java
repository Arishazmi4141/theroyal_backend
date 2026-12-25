package com.theroyal.scheduler.service;

import com.theroyal.accounting.entity.AccountCodes;
import com.theroyal.scheduler.dto.CheckResult;
import com.theroyal.scheduler.dto.Mismatch;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The ledger and loan invariants of spec §14, checked against the stored records. Read only: a
 * mismatch is reported, never fixed (docs/06 §7).
 */
@Component
public class ReconciliationChecks {

  /** Mismatches kept in a run's result; the count is always complete. */
  public static final int MAX_LISTED = 50;

  /** The checks of one run and the rows that failed them. */
  public record Outcome(List<CheckResult> checks, List<Mismatch> mismatches, int mismatchCount) {}

  /** Loans that were disbursed (a draft or cancelled loan never touched the ledger). */
  private static final String BOOKED_LOANS =
      "(SELECT * FROM loan_accounts WHERE status NOT IN ('DRAFT', 'CANCELLED'))";

  private final JdbcTemplate jdbc;

  public ReconciliationChecks(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(readOnly = true)
  public Outcome run() {
    List<CheckResult> checks = new ArrayList<>();
    List<Mismatch> all = new ArrayList<>();

    checks.add(
        check(
            "JOURNALS_BALANCED",
            "Every journal: total debit = total credit",
            null,
            null,
            rows(
                "JOURNALS_BALANCED",
                """
                SELECT j.journal_no AS ref, sum(e.debit) AS expected, sum(e.credit) AS actual
                  FROM ledger_journals j JOIN ledger_entries e ON e.journal_id = j.id
                 GROUP BY j.id, j.journal_no
                HAVING sum(e.debit) <> sum(e.credit)
                 ORDER BY j.id
                """),
            all));

    BigDecimal[] receivable =
        totals(
            "SELECT coalesce(sum(original_principal + topup_principal_total - principal_recovered"
                + " - principal_written_off), 0) FROM "
                + BOOKED_LOANS
                + " l",
            AccountCodes.LOANS_RECEIVABLE,
            true);
    checks.add(
        check(
            "RECEIVABLE_BY_LOAN",
            "Loans receivable (1200) = principal still owed, for every loan",
            receivable[0],
            receivable[1],
            byLoan(
                "RECEIVABLE_BY_LOAN",
                AccountCodes.LOANS_RECEIVABLE,
                "l.original_principal + l.topup_principal_total - l.principal_recovered"
                    + " - l.principal_written_off",
                true),
            all));

    BigDecimal[] interest =
        totals(
            "SELECT coalesce(sum(interest_recognized), 0) FROM " + BOOKED_LOANS + " l",
            AccountCodes.INTEREST_INCOME,
            false);
    checks.add(
        check(
            "INTEREST_BY_LOAN",
            "Interest income (4000) = interest recognised, for every loan",
            interest[0],
            interest[1],
            byLoan(
                "INTEREST_BY_LOAN", AccountCodes.INTEREST_INCOME, "l.interest_recognized", false),
            all));

    checks.add(
        check(
            "LOAN_COLLECTIONS",
            "Each loan's collected, principal and interest = its posted receipts and reversals",
            null,
            null,
            rows(
                "LOAN_COLLECTIONS",
                """
                WITH pay AS (
                    SELECT loan_id,
                           coalesce(sum(amount) FILTER (WHERE status = 'POSTED'), 0) AS collected,
                           sum(principal_portion) AS principal, sum(interest_portion) AS interest
                      FROM payments GROUP BY loan_id),
                     rev AS (
                    SELECT p.loan_id, sum(r.principal_delta) AS principal,
                           sum(r.interest_delta) AS interest
                      FROM payment_reversals r JOIN payments p ON p.id = r.payment_id
                     GROUP BY p.loan_id),
                     src AS (
                    SELECT l.id, l.loan_number,
                           l.total_collected, coalesce(pay.collected, 0) AS collected,
                           l.principal_recovered,
                           coalesce(pay.principal, 0) + coalesce(rev.principal, 0) AS principal,
                           l.interest_recognized,
                           coalesce(pay.interest, 0) + coalesce(rev.interest, 0) AS interest
                      FROM loan_accounts l
                      LEFT JOIN pay ON pay.loan_id = l.id
                      LEFT JOIN rev ON rev.loan_id = l.id)
                SELECT loan_number || ' collected' AS ref, collected AS expected,
                       total_collected AS actual, id, 1 AS k
                  FROM src WHERE collected <> total_collected
                UNION ALL
                SELECT loan_number || ' principal', principal, principal_recovered, id, 2
                  FROM src WHERE principal <> principal_recovered
                UNION ALL
                SELECT loan_number || ' interest', interest, interest_recognized, id, 3
                  FROM src WHERE interest <> interest_recognized
                 ORDER BY id, k
                """),
            all));

    checks.add(
        check(
            "INSTALLMENT_ALLOCATIONS",
            "Each loan's collected amount = the amounts allocated to its installments",
            null,
            null,
            rows(
                "INSTALLMENT_ALLOCATIONS",
                """
                SELECT l.loan_number AS ref, l.total_collected AS expected,
                       coalesce(sum(i.allocated_amount), 0) AS actual
                  FROM loan_accounts l LEFT JOIN loan_installments i ON i.loan_id = l.id
                 GROUP BY l.id, l.loan_number, l.total_collected
                HAVING coalesce(sum(i.allocated_amount), 0) <> l.total_collected
                 ORDER BY l.id
                """),
            all));

    BigDecimal[] badDebt =
        totals(
            "SELECT coalesce(sum(principal_written_off), 0) FROM " + BOOKED_LOANS + " l",
            AccountCodes.BAD_DEBT,
            true);
    checks.add(
        check(
            "WRITE_OFF_BY_LOAN",
            "Bad debt (5100) = principal written off, for every loan",
            badDebt[0],
            badDebt[1],
            byLoan("WRITE_OFF_BY_LOAN", AccountCodes.BAD_DEBT, "l.principal_written_off", true),
            all));

    String recovered =
        "(SELECT sum(r.amount) FROM loan_recoveries r"
            + " WHERE r.loan_id = l.id AND r.status = 'POSTED')";
    BigDecimal[] recovery =
        totals(
            "SELECT coalesce(sum(amount), 0) FROM loan_recoveries WHERE status = 'POSTED'",
            AccountCodes.RECOVERY_INCOME,
            false);
    checks.add(
        check(
            "RECOVERY_BY_LOAN",
            "Recovery income (4200) = posted recoveries after write-off, for every loan",
            recovery[0],
            recovery[1],
            byLoan("RECOVERY_BY_LOAN", AccountCodes.RECOVERY_INCOME, recovered, false),
            all));

    List<Mismatch> listed = all.size() > MAX_LISTED ? all.subList(0, MAX_LISTED) : all;
    return new Outcome(checks, List.copyOf(listed), all.size());
  }

  // ------------------------------------------------------------------ helpers

  private static CheckResult check(
      String code,
      String description,
      BigDecimal expected,
      BigDecimal actual,
      List<Mismatch> found,
      List<Mismatch> all) {
    all.addAll(found);
    return CheckResult.of(code, description, expected, actual, found.size());
  }

  private List<Mismatch> rows(String check, String sql) {
    return jdbc.query(
        sql,
        (rs, i) ->
            new Mismatch(
                check,
                rs.getString("ref"),
                money(rs.getBigDecimal("expected")),
                money(rs.getBigDecimal("actual"))));
  }

  /**
   * Per loan: the expected value from the loan row against the balance of {@code accountCode}'s
   * entries tagged with that loan. Entries tagged with no loan are reported as "(no loan)".
   *
   * @param debitNormal true for an asset (balance = debit − credit), false for income
   */
  private List<Mismatch> byLoan(
      String check, String accountCode, String expected, boolean debitNormal) {
    String balance = debitNormal ? "e.debit - e.credit" : "e.credit - e.debit";
    return jdbc.query(
        """
        WITH g AS (
            SELECT e.loan_id, sum(%s) AS balance
              FROM ledger_entries e JOIN ledger_accounts a ON a.id = e.account_id
             WHERE a.code = ?
             GROUP BY e.loan_id)
        SELECT coalesce(l.loan_number, '(no loan)') AS ref,
               coalesce(%s, 0) AS expected, coalesce(g.balance, 0) AS actual
          FROM %s l FULL JOIN g ON g.loan_id = l.id
         WHERE coalesce(%s, 0) <> coalesce(g.balance, 0)
         ORDER BY l.id NULLS FIRST
        """
            .formatted(balance, expected, BOOKED_LOANS, expected),
        (rs, i) ->
            new Mismatch(
                check,
                rs.getString("ref"),
                money(rs.getBigDecimal("expected")),
                money(rs.getBigDecimal("actual"))),
        accountCode);
  }

  /** [expected total from loans, balance of the account]. */
  private BigDecimal[] totals(String expectedSql, String accountCode, boolean debitNormal) {
    BigDecimal expected = jdbc.queryForObject(expectedSql, BigDecimal.class);
    BigDecimal actual =
        jdbc.queryForObject(
            "SELECT coalesce(sum("
                + (debitNormal ? "e.debit - e.credit" : "e.credit - e.debit")
                + "), 0) FROM ledger_entries e JOIN ledger_accounts a ON a.id = e.account_id"
                + " WHERE a.code = ?",
            BigDecimal.class,
            accountCode);
    return new BigDecimal[] {money(expected), money(actual)};
  }

  private static BigDecimal money(BigDecimal value) {
    return value == null ? BigDecimal.ZERO.setScale(2) : value.setScale(2);
  }
}
