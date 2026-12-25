package com.theroyal.cash.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Balances per the ledger (A-24 position cards).
 *
 * @param capitalIn total recorded in Owner Capital (3000)
 * @param drawings total recorded in Owner Drawings (3100)
 * @param netCapital capital in − drawings
 */
public record CashPositions(
    LocalDate asOf,
    BigDecimal businessCash,
    BigDecimal bank,
    BigDecimal withEmployees,
    BigDecimal total,
    List<EmployeeCash> employees,
    BigDecimal capitalIn,
    BigDecimal drawings,
    BigDecimal netCapital) {

  /**
   * A collector's cash-in-hand.
   *
   * @param acceptedDifference resolved handover differences still on the books (shortage +, excess
   *     −), which are not flagged again
   * @param shouldHandOver {@code inHand − acceptedDifference}
   * @param pendingDiscrepancy the open handover difference waiting for the admin, if any
   */
  public record EmployeeCash(
      UUID employeeId,
      String employeeCode,
      String fullName,
      String status,
      String accountCode,
      BigDecimal inHand,
      BigDecimal acceptedDifference,
      BigDecimal shouldHandOver,
      PendingDiscrepancy pendingDiscrepancy,
      LocalDate lastHandoverDate) {}

  public record PendingDiscrepancy(UUID id, String kind, BigDecimal amount, String movementNo) {}
}
