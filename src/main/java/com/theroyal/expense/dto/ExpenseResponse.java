package com.theroyal.expense.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** One expense (A-22 table and detail). */
public record ExpenseResponse(
    UUID id,
    String expenseNo,
    Category category,
    BigDecimal amount,
    LocalDate expenseDate,
    String paidFrom,
    String payee,
    String notes,
    String status,
    String journalNo,
    String reversalJournalNo,
    String reversalReason,
    Instant reversedAt,
    String reversedBy,
    String createdBy,
    Instant createdAt) {

  public record Category(UUID id, String name, String accountCode) {}
}
