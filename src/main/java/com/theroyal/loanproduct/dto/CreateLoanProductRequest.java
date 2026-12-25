package com.theroyal.loanproduct.dto;

import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.calculation.PricingModel;
import com.theroyal.loan.calculation.RepaymentType;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.util.List;

/**
 * New loan product. Optional fields left out take a sensible value: pricing FLAT_TOTAL for daily
 * and weekly, repayment INSTALLMENTS, grace days and daily collection days from {@code
 * loan.defaults}, bullet term from {@code loan.defaults.monthly}.
 */
public record CreateLoanProductRequest(
    @NotBlank @Size(max = 30) String code,
    @NotBlank @Size(max = 80) String name,
    @Size(max = 300) String description,
    @NotNull LoanType loanType,
    PricingModel pricingModel,
    RepaymentType repaymentType,
    @Min(1) @Max(1000) Integer defaultInstallmentCount,
    @DecimalMin("0") @Digits(integer = 5, fraction = 4) BigDecimal defaultRatePercent,
    @DecimalMin("0") @Digits(integer = 5, fraction = 4) BigDecimal maxInterestPercent,
    @Min(1) @Max(3660) Integer defaultTermDays,
    @Size(max = 7) List<DayOfWeek> collectionDays,
    @Min(0) @Max(90) Integer graceDays,
    @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
        BigDecimal minPrincipal,
    @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
        BigDecimal maxPrincipal) {}
