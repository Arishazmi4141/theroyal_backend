package com.theroyal.expense.dto;

import java.util.UUID;

/** An expense category and its ledger account under 5000. */
public record ExpenseCategoryResponse(
    UUID id, String name, String accountCode, String status, long expenseCount, long version) {}
