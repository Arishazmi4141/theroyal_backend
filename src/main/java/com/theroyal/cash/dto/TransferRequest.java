package com.theroyal.cash.dto;

import com.theroyal.accounting.dto.CashOrBank;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** Business cash deposited in the bank, or withdrawn from it (A-24). */
public record TransferRequest(
    @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
    LocalDate date,
    @NotNull CashOrBank from,
    @NotNull CashOrBank to,
    @Size(max = 60) String referenceNo,
    @Size(max = 300) String notes,
    @Size(max = 10) List<String> acknowledgedWarnings) {}
