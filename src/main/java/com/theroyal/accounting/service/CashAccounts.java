package com.theroyal.accounting.service;

import com.theroyal.accounting.entity.AccountCodes;
import java.util.Locale;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Which cash or bank account money moves through (spec §14 {@code cashAcct}). Each collector gets a
 * cash-in-hand sub-account under 1010 on first use, e.g. {@code 1010-E0003} for TR-E-0003
 * [PROVISIONAL Q-14].
 */
@Service
public class CashAccounts {

  /** One ledger account, as postings need it. */
  public record Account(long id, String code) {}

  private final JdbcTemplate jdbc;

  public CashAccounts(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * The account a collection is received into.
   *
   * @param electronic UPI, bank transfer or other non-cash method → 1100 Bank / UPI
   * @param employeeId the collecting employee, or null when an admin collected
   * @param employeeCashTracking {@code collection.policy.employeeCashTracking}
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public Account forCollection(boolean electronic, Long employeeId, boolean employeeCashTracking) {
    if (electronic) {
      return byCode(AccountCodes.BANK_UPI);
    }
    if (employeeId != null && employeeCashTracking) {
      return employeeCash(employeeId);
    }
    return byCode(AccountCodes.CASH_BUSINESS);
  }

  /** The employee's cash-in-hand account, created if it does not exist yet. */
  @Transactional(propagation = Propagation.MANDATORY)
  public Account employeeCash(long employeeId) {
    var row =
        jdbc.queryForMap("SELECT employee_code, full_name FROM employees WHERE id = ?", employeeId);
    String code =
        AccountCodes.CASH_EMPLOYEES + "-" + suffix((String) row.get("employee_code"), employeeId);
    jdbc.update(
        """
        INSERT INTO ledger_accounts (code, name, type, parent_code, is_header, is_system, employee_id)
        VALUES (?, ?, 'ASSET', ?, false, true, ?)
        ON CONFLICT (employee_id) DO NOTHING
        """,
        code,
        "Cash-in-hand — " + row.get("full_name"),
        AccountCodes.CASH_EMPLOYEES,
        employeeId);
    return jdbc.queryForObject(
        "SELECT id, code FROM ledger_accounts WHERE employee_id = ?",
        (rs, i) -> new Account(rs.getLong(1), rs.getString(2)),
        employeeId);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public Account byId(long id) {
    return jdbc.queryForObject(
        "SELECT id, code FROM ledger_accounts WHERE id = ?",
        (rs, i) -> new Account(rs.getLong(1), rs.getString(2)),
        id);
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public Account byCode(String code) {
    return jdbc.queryForObject(
        "SELECT id, code FROM ledger_accounts WHERE code = ?",
        (rs, i) -> new Account(rs.getLong(1), rs.getString(2)),
        code);
  }

  /** The employee's cash-in-hand account if they ever had one. */
  @Transactional(propagation = Propagation.MANDATORY)
  public java.util.Optional<Account> existingEmployeeCash(long employeeId) {
    return jdbc
        .query(
            "SELECT id, code FROM ledger_accounts WHERE employee_id = ?",
            (rs, i) -> new Account(rs.getLong(1), rs.getString(2)),
            employeeId)
        .stream()
        .findFirst();
  }

  /** Locks the account row, so two handovers of one employee run one after the other. */
  @Transactional(propagation = Propagation.MANDATORY)
  public void lock(long accountId) {
    jdbc.queryForObject(
        "SELECT id FROM ledger_accounts WHERE id = ? FOR UPDATE", Long.class, accountId);
  }

  /** Debit-side balance (Σ debit − Σ credit) of one account. */
  @Transactional(propagation = Propagation.MANDATORY)
  public java.math.BigDecimal balance(long accountId) {
    return jdbc.queryForObject(
            "SELECT coalesce(sum(debit - credit), 0) FROM ledger_entries WHERE account_id = ?",
            java.math.BigDecimal.class,
            accountId)
        .setScale(2);
  }

  /** TR-E-0003 → E0003; anything unusual falls back to the internal id. */
  static String suffix(String employeeCode, long employeeId) {
    String s = employeeCode == null ? "" : employeeCode.toUpperCase(Locale.ROOT);
    if (s.startsWith("TR-")) {
      s = s.substring(3);
    }
    s = s.replaceAll("[^A-Z0-9]", "");
    return s.matches("[A-Z0-9]{1,15}") ? s : "E" + employeeId;
  }
}
