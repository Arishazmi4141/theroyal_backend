package com.theroyal.loan.weekly;

import com.theroyal.loan.calculation.PricingCalculator.FlatInputMode;
import com.theroyal.loan.entity.DisbursementMethod;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;

/**
 * Terms of a new weekly loan (A-13, spec §4.3): FLAT_TOTAL pricing with the same three input modes
 * as a daily loan. The first due date is required and sets the collection weekday. Omitted optional
 * values come from the product, then from {@code loan.defaults.weekly}.
 *
 * @param installmentCount the number of weeks (at most 520, about 10 years)
 * @param acknowledgedWarnings the warning codes from the preview the admin confirmed
 */
public record WeeklyLoanRequest(
    @NotNull UUID customerId,
    @Size(max = 30) String productCode,
    @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
        BigDecimal principal,
    @NotNull FlatInputMode inputMode,
    @DecimalMin("0") @Digits(integer = 12, fraction = 2) BigDecimal totalPayable,
    @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
        BigDecimal installmentAmount,
    @DecimalMin("0") @Digits(integer = 5, fraction = 4) BigDecimal ratePercent,
    @Min(1) @Max(520) Integer installmentCount,
    LocalDate disbursementDate,
    @NotNull LocalDate firstDueDate,
    @NotNull DisbursementMethod disbursementMethod,
    @Size(max = 2000) String notes,
    @Size(max = 20) Set<String> acknowledgedWarnings) {}
