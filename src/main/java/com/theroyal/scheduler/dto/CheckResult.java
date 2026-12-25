package com.theroyal.scheduler.dto;

import java.math.BigDecimal;

/**
 * One reconciliation check (spec §14 invariants).
 *
 * @param expected total the books should show, when the check compares totals (else null)
 * @param actual total the books show
 * @param mismatches rows that disagree
 * @param passed no row disagrees
 */
public record CheckResult(
    String code,
    String description,
    BigDecimal expected,
    BigDecimal actual,
    int mismatches,
    boolean passed) {

  public static CheckResult of(
      String code, String description, BigDecimal expected, BigDecimal actual, int mismatches) {
    return new CheckResult(code, description, expected, actual, mismatches, mismatches == 0);
  }
}
