package com.theroyal.expense.dto;

import com.theroyal.accounting.dto.CashOrBank;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * An expense paid by the business (A-22). Attachments wait for the storage decision (Q-26).
 *
 * @param expenseDate today by default; never in the future
 */
public record ExpenseRequest(
    @NotNull UUID categoryId,
    @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
    LocalDate expenseDate,
    @NotNull CashOrBank paidFrom,
    @Size(max = 120) String payee,
    @Size(max = 500) String notes,
    @Size(max = 10) List<String> acknowledgedWarnings) {}
