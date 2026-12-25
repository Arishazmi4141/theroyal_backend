package com.theroyal.dashboard.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Collectors' target against collections (spec §15, Q-21 default). Daily loans only.
 *
 * @param officeCollected collections recorded by administrators (no collector)
 */
public record EmployeePerformance(
    LocalDate from,
    LocalDate to,
    List<Row> rows,
    Row totals,
    BigDecimal officeCollected,
    int officeReceipts) {

  /**
   * @param target amount due in the period on the daily loans of customers assigned to the employee
   *     on each due date
   * @param collected the employee's collections in the period, net of reversals posted in it
   * @param efficiency collected ÷ target × 100; null when the target is zero
   * @param assignedCustomers current assignments; {@code cashInHand} current balance of 1010-x
   */
  public record Row(
      UUID employeeId,
      String employeeCode,
      String fullName,
      String status,
      BigDecimal target,
      BigDecimal collected,
      BigDecimal efficiency,
      int receipts,
      int assignedCustomers,
      BigDecimal cashInHand) {}
}
