package com.theroyal.cash.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One cash movement (A-24 movements tab). Money always moves from {@code fromAccount} to {@code
 * toAccount}.
 *
 * @param expectedAmount handovers: the collector's cash-in-hand when it was recorded
 * @param acceptedDifference handovers: resolved differences still on the books then (shortage +,
 *     excess −); the handover was measured against {@code expectedAmount − acceptedDifference}
 * @param discrepancy handovers: the difference it found, if any (Q-15)
 */
public record CashMovementResponse(
    UUID id,
    String movementNo,
    String type,
    BigDecimal amount,
    LocalDate date,
    String fromAccount,
    String fromAccountName,
    String toAccount,
    String toAccountName,
    Employee employee,
    BigDecimal expectedAmount,
    BigDecimal acceptedDifference,
    Discrepancy discrepancy,
    String differenceReason,
    String referenceNo,
    String notes,
    String status,
    String journalNo,
    String reversalJournalNo,
    String reversalReason,
    Instant reversedAt,
    String reversedBy,
    String createdBy,
    Instant createdAt) {

  public record Employee(UUID id, String employeeCode, String fullName) {}

  public record Discrepancy(UUID id, String kind, BigDecimal amount, String status) {}
}
