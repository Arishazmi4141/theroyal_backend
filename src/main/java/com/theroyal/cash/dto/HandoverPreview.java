package com.theroyal.cash.dto;

import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;

/**
 * What a handover would record (A-24 confirmation, Q-15). Nothing is saved.
 *
 * @param inHand the collector's cash-in-hand per the books
 * @param acceptedDifference differences the admin already resolved that stay on the books (shortage
 *     +, excess −); they are not flagged again
 * @param shouldHandOver {@code inHand − acceptedDifference}
 * @param difference what the handover would leave open: SHORTAGE / EXCESS and its amount, or null
 * @param supersedes the collector's pending discrepancy, which this handover's figure replaces
 * @param warnings codes to acknowledge with their messages
 */
public record HandoverPreview(
    Employee employee,
    BigDecimal inHand,
    BigDecimal acceptedDifference,
    BigDecimal shouldHandOver,
    BigDecimal amount,
    Difference difference,
    CashDiscrepancyResponse supersedes,
    List<Warning> warnings) {

  public record Employee(UUID id, String employeeCode, String fullName) {}

  public record Difference(String kind, BigDecimal amount) {}

  public record Warning(String code, String message) {}
}
