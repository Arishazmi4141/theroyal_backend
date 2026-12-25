package com.theroyal.common.numbering;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Gap-free business numbers (customer refs, employee codes, later loan and receipt numbers). The
 * {@code UPDATE … RETURNING} row lock is held until the caller's transaction ends, so numbers are
 * strictly sequential and a rollback hands the number back.
 */
@Service
public class NumberSequenceService {

  public static final String CUSTOMER = "CUSTOMER";
  public static final String EMPLOYEE = "EMPLOYEE";
  public static final String LOAN_DAILY = "LOAN_DAILY";
  public static final String LOAN_WEEKLY = "LOAN_WEEKLY";
  public static final String LOAN_MONTHLY = "LOAN_MONTHLY";
  public static final String JOURNAL = "JOURNAL";
  public static final String RECEIPT = "RECEIPT";
  public static final String CASH_MOVEMENT = "CASH_MOVEMENT";
  public static final String EXPENSE = "EXPENSE";
  public static final String EXPENSE_ACCOUNT = "EXPENSE_ACCOUNT";

  private final JdbcTemplate jdbc;

  public NumberSequenceService(JdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** E.g. {@code TR-C-00042}. Must run inside the business transaction that uses the number. */
  @Transactional(propagation = Propagation.MANDATORY)
  public String next(String sequence) {
    return jdbc.queryForObject(
        """
        UPDATE number_sequences
           SET next_value = next_value + 1, updated_at = now()
         WHERE name = ?
        RETURNING prefix, pad_width, next_value - 1 AS value
        """,
        (rs, i) -> format(rs.getString("prefix"), rs.getInt("pad_width"), rs.getLong("value")),
        sequence);
  }

  /**
   * A number that restarts at 1 in each {@code period} (each period keeps its own counter), e.g.
   * {@code DL-2026-00001} for period {@code 2026}. Must run inside the business transaction that
   * uses the number.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public String nextInPeriod(String sequence, String period) {
    if (period == null || !period.matches("[0-9A-Z]{1,10}")) {
      throw new IllegalArgumentException("invalid period key");
    }
    Long value =
        jdbc.queryForObject(
            """
            INSERT INTO number_sequence_periods (name, period_key, next_value)
            VALUES (?, ?, 2)
            ON CONFLICT (name, period_key)
            DO UPDATE SET next_value = number_sequence_periods.next_value + 1, updated_at = now()
            RETURNING next_value - 1
            """,
            Long.class,
            sequence,
            period);
    return jdbc.queryForObject(
        "SELECT prefix, pad_width FROM number_sequences WHERE name = ?",
        (rs, i) -> format(rs.getString("prefix") + period + "-", rs.getInt("pad_width"), value),
        sequence);
  }

  static String format(String prefix, int padWidth, long value) {
    String digits = Long.toString(value);
    return prefix + "0".repeat(Math.max(0, padWidth - digits.length())) + digits;
  }
}
