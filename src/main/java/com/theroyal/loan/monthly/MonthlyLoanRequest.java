package com.theroyal.loan.monthly;

import com.theroyal.loan.calculation.PricingModel;
import com.theroyal.loan.calculation.RepaymentType;
import com.theroyal.loan.entity.DisbursementMethod;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * Terms of a new monthly loan (A-16, spec §4.4). The pricing model decides which value is used:
 *
 * <ul>
 *   <li>{@code FIXED_TOTAL}: {@code totalPayable};
 *   <li>{@code MONTHLY_RATE}: {@code ratePercent} (% per month, flat) and {@code months};
 *   <li>{@code FIXED_INTEREST}: {@code interestAmount};
 *   <li>{@code CUSTOM}: {@code installments} (date and amount of each).
 * </ul>
 *
 * Repayment is a {@code BULLET} ({@code termDays} after disbursement) or monthly {@code
 * INSTALLMENTS} ({@code installmentCount}, anchored to {@code firstDueDate}). A value that the
 * chosen model or repayment does not use is refused rather than ignored. Omitted values come from
 * the product, then from {@code loan.defaults.monthly}.
 */
public record MonthlyLoanRequest(
    @NotNull UUID customerId,
    @Size(max = 30) String productCode,
    @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
        BigDecimal principal,
    PricingModel pricingModel,
    RepaymentType repaymentType,
    @DecimalMin("0") @Digits(integer = 12, fraction = 2) BigDecimal totalPayable,
    @DecimalMin("0") @Digits(integer = 5, fraction = 4) BigDecimal ratePercent,
    @Min(1) @Max(120) Integer months,
    @DecimalMin("0") @Digits(integer = 12, fraction = 2) BigDecimal interestAmount,
    @Min(1) @Max(3660) Integer termDays,
    @Min(1) @Max(120) Integer installmentCount,
    LocalDate firstDueDate,
    @Size(max = 120) List<@NotNull @Valid CustomInstallment> installments,
    LocalDate disbursementDate,
    @NotNull DisbursementMethod disbursementMethod,
    @Size(max = 2000) String notes,
    @Size(max = 20) Set<String> acknowledgedWarnings) {

  /** One installment of a CUSTOM plan, agreed with the customer as is. */
  public record CustomInstallment(
      @NotNull LocalDate dueDate,
      @NotNull @DecimalMin(value = "0", inclusive = false) @Digits(integer = 12, fraction = 2)
          BigDecimal amount) {}
}
