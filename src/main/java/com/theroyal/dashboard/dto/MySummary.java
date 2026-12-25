package com.theroyal.dashboard.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * The collector's own dashboard (E-01). Never business totals, other employees, profit or the
 * principal/interest split.
 *
 * @param assignedCustomers customers currently assigned to the caller
 * @param activeLoans their ACTIVE daily loans
 */
public record MySummary(
    LocalDate asOf,
    int assignedCustomers,
    int activeLoans,
    Today today,
    Overdue overdue,
    Cash cash) {

  /**
   * Same figures as Today's Collection (E-05).
   *
   * @param target amount due at the start of the day (today's installments + arrears)
   * @param collectedPercent collected ÷ target × 100; null when the target is zero
   * @param toCollect loans with something still due today
   */
  public record Today(
      BigDecimal target,
      BigDecimal collected,
      BigDecimal collectedPercent,
      BigDecimal remaining,
      int receipts,
      int toCollect,
      int done) {}

  /** Loans with installments unpaid beyond the grace days, and that amount. */
  public record Overdue(int loans, BigDecimal amount) {}

  /**
   * @param tracked false when the caller has no cash-in-hand account yet
   */
  public record Cash(boolean tracked, BigDecimal inHand) {}
}
