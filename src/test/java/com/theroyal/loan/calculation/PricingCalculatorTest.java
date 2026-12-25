package com.theroyal.loan.calculation;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theroyal.loan.calculation.PricingCalculator.FlatInputMode;
import java.math.BigDecimal;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

/** Spec §4 pricing, including test vectors TV-01..04, TV-22 and TV-23 (docs/05 §17). */
class PricingCalculatorTest {

  static BigDecimal m(String value) {
    return new BigDecimal(value);
  }

  @Test
  void tv01_modeA_totalAmount() {
    Pricing p = PricingCalculator.flatTotal(m("20000.00"), 120, FlatInputMode.TOTAL, m("24000.00"));
    assertThat(p.interest()).isEqualByComparingTo("4000.00");
    assertThat(p.installmentAmount()).isEqualByComparingTo("200.00");
    assertThat(p.lastInstallmentAmount()).isEqualByComparingTo("200.00");
    assertThat(p.installmentCount()).isEqualTo(120);
    assertThat(p.warnings()).isEmpty();
    assertThat(p.interestPercent()).isEqualByComparingTo("20.0000");
  }

  @Test
  void tv02_remainderOnLastInstallmentAndPaiseWarning() {
    Pricing p = PricingCalculator.flatTotal(m("20000"), 110, FlatInputMode.TOTAL, m("24000"));
    assertThat(p.installmentAmount()).isEqualByComparingTo("218.18");
    assertThat(p.lastInstallmentAmount()).isEqualByComparingTo("218.38");
    assertThat(p.installmentAmounts()).hasSize(110);
    assertThat(sum(p.installmentAmounts())).isEqualByComparingTo("24000.00");
    assertThat(p.warnings()).containsExactly(TermsWarning.INSTALLMENT_HAS_PAISE);
  }

  @Test
  void tv03_modeC_flatRate() {
    Pricing p = PricingCalculator.flatTotal(m("15000.00"), 100, FlatInputMode.RATE, m("20"));
    assertThat(p.totalPayable()).isEqualByComparingTo("18000.00");
    assertThat(p.installmentAmount()).isEqualByComparingTo("180.00");
  }

  @Test
  void tv04_modeB_installmentAmount() {
    Pricing p = PricingCalculator.flatTotal(m("10000.00"), 80, FlatInputMode.INSTALLMENT, m("150"));
    assertThat(p.totalPayable()).isEqualByComparingTo("12000.00");
    assertThat(p.interest()).isEqualByComparingTo("2000.00");
    assertThat(p.lastInstallmentAmount()).isEqualByComparingTo("150.00");
  }

  @Test
  void tv22_monthlyBulletFixedTotal() {
    Pricing p = PricingCalculator.fixedTotal(m("10000"), m("12000"), 1);
    assertThat(p.installmentAmounts()).containsExactly(m("12000.00"));
    assertThat(p.interest()).isEqualByComparingTo("2000.00");
  }

  @Test
  void tv23_monthlyRateFlatOverThreeMonths() {
    Pricing p = PricingCalculator.monthlyRate(m("10000"), m("3"), 3, 3);
    assertThat(p.totalPayable()).isEqualByComparingTo("10900.00");
    assertThat(p.installmentAmounts())
        .extracting(BigDecimal::toPlainString)
        .containsExactly("3633.33", "3633.33", "3633.34");
  }

  @Test
  void fixedInterestAndCustom() {
    assertThat(PricingCalculator.fixedInterest(m("10000"), m("1500"), 1).totalPayable())
        .isEqualByComparingTo("11500.00");
    Pricing custom =
        PricingCalculator.custom(m("10000"), List.of(m("4000"), m("4000.50"), m("3000")));
    assertThat(custom.totalPayable()).isEqualByComparingTo("11000.50");
    assertThat(custom.installmentCount()).isEqualTo(3);
    assertThat(custom.lastInstallmentAmount()).isEqualByComparingTo("3000.00");
    assertThat(custom.warnings()).containsExactly(TermsWarning.INSTALLMENT_HAS_PAISE);
  }

  @Test
  void rateRoundsHalfUp() {
    // 333.33 × 1.125 = 374.996… → 375.00
    Pricing p = PricingCalculator.flatTotal(m("333.33"), 3, FlatInputMode.RATE, m("12.5"));
    assertThat(p.totalPayable()).isEqualByComparingTo("375.00");
  }

  @Test
  void zeroInterestIsAWarningNotAnError() {
    Pricing p = PricingCalculator.flatTotal(m("12000"), 120, FlatInputMode.TOTAL, m("12000"));
    assertThat(p.interest()).isEqualByComparingTo("0.00");
    assertThat(p.warnings()).containsExactly(TermsWarning.ZERO_INTEREST);
  }

  @ParameterizedTest
  @CsvSource({"24000.00,7", "24000.00,120", "100.01,3", "99999.99,1000", "0.10,10", "1.00,1"})
  void installmentsAlwaysAddUpToTheTotal(String total, int n) {
    Pricing p = PricingCalculator.flatTotal(m("0.10"), n, FlatInputMode.TOTAL, m(total));
    assertThat(sum(p.installmentAmounts())).isEqualByComparingTo(total);
    assertThat(p.lastInstallmentAmount()).isGreaterThanOrEqualTo(p.installmentAmount());
    assertThat(p.interest().add(p.principal())).isEqualByComparingTo(p.totalPayable());
    assertThat(p.totalPayable().scale()).isEqualTo(2);
  }

  @Test
  void rejectsTotalBelowPrincipal() {
    assertTerms(
        () -> PricingCalculator.flatTotal(m("20000"), 120, FlatInputMode.TOTAL, m("19999.99")),
        "totalPayable",
        "TOTAL_BELOW_PRINCIPAL");
    assertTerms(
        () -> PricingCalculator.flatTotal(m("20000"), 100, FlatInputMode.INSTALLMENT, m("150")),
        "installmentAmount",
        "TOTAL_BELOW_PRINCIPAL");
    assertTerms(
        () -> PricingCalculator.custom(m("10000"), List.of(m("5000"), m("4999"))),
        "installments",
        "TOTAL_BELOW_PRINCIPAL");
  }

  @Test
  void rejectsBadNumbers() {
    assertTerms(
        () -> PricingCalculator.flatTotal(m("0"), 10, FlatInputMode.TOTAL, m("100")),
        "principal",
        "AMOUNT_NOT_POSITIVE");
    assertTerms(
        () -> PricingCalculator.flatTotal(m("100.001"), 10, FlatInputMode.TOTAL, m("200")),
        "principal",
        "TOO_MANY_DECIMALS");
    assertTerms(
        () -> PricingCalculator.flatTotal(m("100"), 0, FlatInputMode.TOTAL, m("200")),
        "installmentCount",
        "OUT_OF_RANGE");
    assertTerms(
        () -> PricingCalculator.flatTotal(m("100"), 1001, FlatInputMode.TOTAL, m("200")),
        "installmentCount",
        "OUT_OF_RANGE");
    assertTerms(
        () -> PricingCalculator.flatTotal(m("0.01"), 10, FlatInputMode.TOTAL, m("0.05")),
        "installmentCount",
        "INSTALLMENT_TOO_SMALL");
    assertTerms(
        () -> PricingCalculator.flatTotal(m("100"), 10, FlatInputMode.RATE, m("-1")),
        "ratePercent",
        "AMOUNT_NEGATIVE");
    assertTerms(
        () -> PricingCalculator.flatTotal(m("100"), 10, FlatInputMode.RATE, m("1.00001")),
        "ratePercent",
        "TOO_MANY_DECIMALS");
    assertTerms(
        () -> PricingCalculator.flatTotal(m("100"), 10, FlatInputMode.TOTAL, null),
        "totalPayable",
        "REQUIRED");
    assertTerms(
        () -> PricingCalculator.flatTotal(m("999999999999.99"), 10, FlatInputMode.RATE, m("10")),
        "ratePercent",
        "AMOUNT_TOO_LARGE");
    assertTerms(
        () -> PricingCalculator.monthlyRate(m("100"), m("3"), 0, 1), "months", "OUT_OF_RANGE");
    assertTerms(() -> PricingCalculator.custom(m("100"), List.of()), "installments", "REQUIRED");
    assertTerms(
        () -> PricingCalculator.custom(m("100"), List.of(m("200"), m("0"))),
        "installments[1].amount",
        "AMOUNT_NOT_POSITIVE");
  }

  static BigDecimal sum(List<BigDecimal> values) {
    return values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  static void assertTerms(Runnable action, String field, String code) {
    assertThatThrownBy(action::run)
        .isInstanceOfSatisfying(
            IllegalTermsException.class,
            e -> {
              assertThat(e.field()).isEqualTo(field);
              assertThat(e.code()).isEqualTo(code);
            });
  }
}
