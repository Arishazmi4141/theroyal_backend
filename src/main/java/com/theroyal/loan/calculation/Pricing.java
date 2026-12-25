package com.theroyal.loan.calculation;

import java.math.BigDecimal;
import java.util.List;
import java.util.Set;

/**
 * The money side of a contract: principal {@code P₀}, interest {@code I}, total payable {@code T}
 * and the amount of every installment (spec §4). Always satisfies {@code T = P₀ + I} and {@code T =
 * Σ installmentAmounts}.
 *
 * @param installmentAmount the regular installment {@code a} (the first one for a custom plan)
 * @param lastInstallmentAmount {@code last}: absorbs the rounding remainder
 */
public record Pricing(
    BigDecimal principal,
    BigDecimal interest,
    BigDecimal totalPayable,
    BigDecimal installmentAmount,
    BigDecimal lastInstallmentAmount,
    int installmentCount,
    List<BigDecimal> installmentAmounts,
    Set<TermsWarning> warnings) {

  public Pricing {
    installmentAmounts = List.copyOf(installmentAmounts);
    warnings = Set.copyOf(warnings);
  }

  /** Total interest as a % of principal (4 decimals), compared with a product's cap. */
  public BigDecimal interestPercent() {
    return Amounts.interestPercent(interest, principal);
  }
}
