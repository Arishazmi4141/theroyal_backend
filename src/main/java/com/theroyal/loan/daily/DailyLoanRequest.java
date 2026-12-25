package com.theroyal.loan.daily;

import com.theroyal.loan.calculation.PricingCalculator.FlatInputMode;
import com.theroyal.loan.entity.DisbursementMethod;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Terms of a new daily loan (A-09, spec §4.1). Exactly one of {@code totalPayable}, {@code
 * installmentAmount}, {@code ratePercent} is used, chosen by {@code inputMode}. Omitted optional
 * values come from the product, then from {@code loan.defaults}.
 *
 * @param acknowledgedWarnings the warning codes from the preview the admin confirmed; creation is
 *     refused while any current warning is not acknowledged
 */
public record DailyLoanRequest(
    @NotNull UUID customerId,
    @Size(max = 30) String productCode,
    @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
        BigDecimal principal,
    @NotNull FlatInputMode inputMode,
    @DecimalMin("0") @Digits(integer = 12, fraction = 2) BigDecimal totalPayable,
    @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
        BigDecimal installmentAmount,
    @DecimalMin("0") @Digits(integer = 5, fraction = 4) BigDecimal ratePercent,
    @Min(1) @Max(1000) Integer installmentCount,
    LocalDate disbursementDate,
    LocalDate firstDueDate,
    @Size(max = 7) List<DayOfWeek> collectionDays,
    UUID collectorEmployeeId,
    @NotNull DisbursementMethod disbursementMethod,
    @Size(max = 2000) String notes,
    @Size(max = 20) Set<String> acknowledgedWarnings) {}
