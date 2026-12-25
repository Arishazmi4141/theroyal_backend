package com.theroyal.cash.dto;

import com.theroyal.accounting.dto.CashOrBank;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * Owner capital in, or a drawing out (A-24): into or out of business cash or the bank.
 *
 * @param date the business date, today by default (older book entries may be entered)
 */
public record CapitalRequest(
    @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
    LocalDate date,
    @NotNull CashOrBank account,
    @Size(max = 60) String referenceNo,
    @Size(max = 300) String notes,
    @Size(max = 10) List<String> acknowledgedWarnings) {}
