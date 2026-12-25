package com.theroyal.loanproduct.dto;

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
 * Full replacement of a product's editable terms (code and loan type are fixed). {@code version}
 * from the last read (409 if stale). Existing loans are not affected.
 */
public record UpdateLoanProductRequest(
    @NotNull Long version,
    @NotBlank @Size(max = 80) String name,
    @Size(max = 300) String description,
    @NotNull PricingModel pricingModel,
    @NotNull RepaymentType repaymentType,
    @Min(1) @Max(1000) Integer defaultInstallmentCount,
    @DecimalMin("0") @Digits(integer = 5, fraction = 4) BigDecimal defaultRatePercent,
    @DecimalMin("0") @Digits(integer = 5, fraction = 4) BigDecimal maxInterestPercent,
    @Min(1) @Max(3660) Integer defaultTermDays,
    @Size(max = 7) List<DayOfWeek> collectionDays,
    @NotNull @Min(0) @Max(90) Integer graceDays,
    @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
        BigDecimal minPrincipal,
    @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
        BigDecimal maxPrincipal) {}
