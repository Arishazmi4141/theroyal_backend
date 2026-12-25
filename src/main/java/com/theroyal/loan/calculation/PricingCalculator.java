package com.theroyal.loan.calculation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.Collections;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;

/**
 * Contract pricing for every loan type (spec §4.1, §4.3, §4.4). Pure functions: no database, no
 * clock. Installment split rounds the regular installment DOWN to 2 decimals; the last installment
 * absorbs the remainder.
 */
public final class PricingCalculator {

  public static final int MAX_INSTALLMENTS = 1000;

  /** Daily and weekly input modes (spec §4.1). */
  public enum FlatInputMode {
    /** A: total payable {@code T} entered. */
    TOTAL,
    /** B: installment amount {@code a} entered. */
    INSTALLMENT,
    /** C: flat rate {@code r} % for the whole tenure. */
    RATE
  }

  private PricingCalculator() {}

  /** FLAT_TOTAL pricing for daily and weekly loans (OD-1). */
  public static Pricing flatTotal(
      BigDecimal principal, int installmentCount, FlatInputMode mode, BigDecimal value) {
    BigDecimal p = Amounts.positiveMoney(principal, "principal");
    int n = count(installmentCount);
    return switch (mode) {
      case TOTAL -> split(p, Amounts.money(value, "totalPayable"), n, "totalPayable");
      case INSTALLMENT -> {
        BigDecimal a = Amounts.positiveMoney(value, "installmentAmount");
        BigDecimal t = Amounts.withinRange(a.multiply(BigDecimal.valueOf(n)), "installmentAmount");
        yield build(p, t, Collections.nCopies(n, a), "installmentAmount");
      }
      case RATE -> {
        BigDecimal r = Amounts.rate(value, "ratePercent");
        BigDecimal t =
            Amounts.withinRange(
                p.multiply(Amounts.HUNDRED.add(r)).divide(Amounts.HUNDRED, 2, RoundingMode.HALF_UP),
                "ratePercent");
        yield split(p, t, n, "ratePercent");
      }
    };
  }

  /** Monthly FIXED_TOTAL: the agreed total, e.g. ₹10,000 → ₹12,000. */
  public static Pricing fixedTotal(BigDecimal principal, BigDecimal total, int installmentCount) {
    BigDecimal p = Amounts.positiveMoney(principal, "principal");
    return split(p, Amounts.money(total, "totalPayable"), count(installmentCount), "totalPayable");
  }

  /**
   * Monthly MONTHLY_RATE: {@code T = round_half_up(P₀ × (1 + r/100 × m), 2)}, flat and
   * non-compounding [PROVISIONAL Q-31].
   */
  public static Pricing monthlyRate(
      BigDecimal principal, BigDecimal ratePercentPerMonth, int months, int installmentCount) {
    BigDecimal p = Amounts.positiveMoney(principal, "principal");
    BigDecimal r = Amounts.rate(ratePercentPerMonth, "ratePercent");
    if (months < 1 || months > 120) {
      throw new IllegalTermsException("months", "OUT_OF_RANGE", "must be between 1 and 120");
    }
    BigDecimal factor = Amounts.HUNDRED.add(r.multiply(BigDecimal.valueOf(months)));
    BigDecimal t =
        Amounts.withinRange(
            p.multiply(factor).divide(Amounts.HUNDRED, 2, RoundingMode.HALF_UP), "ratePercent");
    return split(p, t, count(installmentCount), "ratePercent");
  }

  /** Monthly FIXED_INTEREST: {@code T = P₀ + Iₓ}. */
  public static Pricing fixedInterest(
      BigDecimal principal, BigDecimal interest, int installmentCount) {
    BigDecimal p = Amounts.positiveMoney(principal, "principal");
    BigDecimal i = Amounts.money(interest, "interestAmount");
    BigDecimal t = Amounts.withinRange(p.add(i), "interestAmount");
    return split(p, t, count(installmentCount), "interestAmount");
  }

  /** Monthly CUSTOM: the admin lists every installment amount; {@code T = Σ amounts}. */
  public static Pricing custom(BigDecimal principal, List<BigDecimal> amounts) {
    BigDecimal p = Amounts.positiveMoney(principal, "principal");
    if (amounts == null || amounts.isEmpty()) {
      throw new IllegalTermsException("installments", "REQUIRED", "add at least one installment");
    }
    count(amounts.size());
    List<BigDecimal> checked = new ArrayList<>(amounts.size());
    BigDecimal t = BigDecimal.ZERO.setScale(2);
    for (int i = 0; i < amounts.size(); i++) {
      BigDecimal a = Amounts.positiveMoney(amounts.get(i), "installments[" + i + "].amount");
      checked.add(a);
      t = Amounts.withinRange(t.add(a), "installments");
    }
    return build(p, t, checked, "installments");
  }

  /**
   * Splits {@code t} into {@code n} installments: {@code a} rounded down, remainder on the last.
   */
  static Pricing split(BigDecimal p, BigDecimal t, int n, String totalField) {
    BigDecimal a = t.divide(BigDecimal.valueOf(n), 2, RoundingMode.DOWN);
    if (a.signum() == 0) {
      throw new IllegalTermsException(
          "installmentCount",
          "INSTALLMENT_TOO_SMALL",
          "is too large for this total: each installment would be ₹0.00");
    }
    BigDecimal last = t.subtract(a.multiply(BigDecimal.valueOf(n - 1L)));
    List<BigDecimal> amounts = new ArrayList<>(Collections.nCopies(n - 1, a));
    amounts.add(last);
    return build(p, t, amounts, totalField);
  }

  private static Pricing build(
      BigDecimal p, BigDecimal t, List<BigDecimal> amounts, String totalField) {
    if (t.compareTo(p) < 0) {
      throw new IllegalTermsException(
          totalField, "TOTAL_BELOW_PRINCIPAL", "total payable must not be less than the principal");
    }
    BigDecimal interest = t.subtract(p);
    Set<TermsWarning> warnings = EnumSet.noneOf(TermsWarning.class);
    if (interest.signum() == 0) {
      warnings.add(TermsWarning.ZERO_INTEREST);
    }
    BigDecimal regular = amounts.get(0);
    boolean paise =
        amounts.size() == 1
            ? !Amounts.isWholeRupee(regular)
            : amounts.subList(0, amounts.size() - 1).stream()
                .anyMatch(x -> !Amounts.isWholeRupee(x));
    if (paise) {
      warnings.add(TermsWarning.INSTALLMENT_HAS_PAISE);
    }
    return new Pricing(
        p,
        interest,
        t,
        regular,
        amounts.get(amounts.size() - 1),
        amounts.size(),
        amounts,
        warnings);
  }

  private static int count(int n) {
    if (n < 1 || n > MAX_INSTALLMENTS) {
      throw new IllegalTermsException(
          "installmentCount", "OUT_OF_RANGE", "must be between 1 and " + MAX_INSTALLMENTS);
    }
    return n;
  }
}
