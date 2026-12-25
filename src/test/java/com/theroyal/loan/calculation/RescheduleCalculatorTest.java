package com.theroyal.loan.calculation;

import static com.theroyal.loan.calculation.PricingCalculatorTest.m;
import static com.theroyal.loan.calculation.ScheduleDatesTest.d;
import static com.theroyal.loan.calculation.TopupCalculatorTest.DAILY;
import static com.theroyal.loan.calculation.TopupCalculatorTest.l1;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Spec §9 reschedule: a top-up with nothing added, optionally folding arrears. */
class RescheduleCalculatorTest {

  private static BigDecimal sum(TopupCalculator.Segment s) {
    return s.lines().stream().map(Schedule.Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
  }

  @Test
  void hardshipHalvesTheInstallmentAndDoublesTheRemainingDays() {
    TopupCalculator.Segment s =
        RescheduleCalculator.calculate(
            l1(61), m("100"), d("30-01-2027"), d("30-01-2027"), false, DAILY);
    assertThat(s.keptCount()).isEqualTo(61);
    assertThat(s.supersededIds()).hasSize(59).startsWith(62L).endsWith(120L);
    assertThat(s.foldedCount()).isZero();
    assertThat(s.futureUnpaid()).isEqualByComparingTo("11800.00");
    assertThat(s.segmentTotal()).isEqualByComparingTo("11800.00");
    assertThat(s.count()).isEqualTo(118);
    assertThat(s.firstDueDate()).isEqualTo(d("31-01-2027"));
    assertThat(s.expectedEndDate()).isEqualTo(d("28-05-2027"));
    assertThat(sum(s)).isEqualByComparingTo("11800.00");
  }

  @Test
  void foldingMovesOpenArrearsIntoTheSegment() {
    // 50 paid; today 30-01-2027 (seq 61): seq 51..60 are arrears, seq 61 is due today.
    TopupCalculator.Segment s =
        RescheduleCalculator.calculate(
            l1(50), m("200"), d("30-01-2027"), d("30-01-2027"), true, DAILY);
    assertThat(s.foldedCount()).isEqualTo(10);
    assertThat(s.foldedUnpaid()).isEqualByComparingTo("2000.00");
    assertThat(s.futureUnpaid()).isEqualByComparingTo("11800.00");
    assertThat(s.supersededIds()).hasSize(69).contains(51L, 60L, 62L, 120L).doesNotContain(61L);
    assertThat(s.keptCount()).isEqualTo(51);
    assertThat(s.segmentTotal()).isEqualByComparingTo("13800.00");
    assertThat(s.count()).isEqualTo(69);
    assertThat(s.lines().get(0).seq()).isEqualTo(62);

    TopupCalculator.Segment kept =
        RescheduleCalculator.calculate(
            l1(50), m("200"), d("30-01-2027"), d("30-01-2027"), false, DAILY);
    assertThat(kept.foldedCount()).isZero();
    assertThat(kept.segmentTotal()).isEqualByComparingTo("11800.00");
  }

  @Test
  void aPartPaidArrearFoldsAtWhatIsStillOpen() {
    List<InstallmentSnapshot> loan = new ArrayList<>(l1(50));
    loan.set(50, loan.get(50).withPart(new InstallmentSnapshot.Part(d("22-01-2027"), m("50.00"))));
    TopupCalculator.Segment s =
        RescheduleCalculator.calculate(
            loan, m("200"), d("30-01-2027"), d("30-01-2027"), true, DAILY);
    assertThat(s.foldedUnpaid()).isEqualByComparingTo("1950.00");
    assertThat(s.segmentTotal()).isEqualByComparingTo("13750.00");
    assertThat(s.lastInstallmentAmount()).isEqualByComparingTo("150.00");
  }

  @Test
  void aLaterEffectiveDateKeepsTheInstallmentsBeforeIt() {
    TopupCalculator.Segment s =
        RescheduleCalculator.calculate(
            l1(61), m("100"), d("09-02-2027"), d("30-01-2027"), true, DAILY);
    // Nothing is in arrears; seq 62..71 (31-01..09-02) stay, seq 72..120 move.
    assertThat(s.foldedCount()).isZero();
    assertThat(s.keptCount()).isEqualTo(71);
    assertThat(s.futureUnpaid()).isEqualByComparingTo("9800.00");
    assertThat(s.firstDueDate()).isEqualTo(d("10-02-2027"));
  }

  @Test
  void nothingOpenOrMonthlyIsRefused() {
    assertThatThrownBy(() ->
            RescheduleCalculator.calculate(
                l1(120), m("200"), d("30-03-2027"), d("30-03-2027"), true, DAILY))
        .isInstanceOfSatisfying(
            IllegalTermsException.class,
            e -> assertThat(e.code()).isEqualTo(TopupCalculator.NOTHING_TO_RESCHEDULE));
    assertThatThrownBy(() ->
            RescheduleCalculator.calculate(
                l1(10),
                m("200"),
                d("30-01-2027"),
                d("30-01-2027"),
                false,
                new TopupCalculator.Calendar(LoanType.MONTHLY, d("01-12-2026"), null, Set.of())))
        .isInstanceOfSatisfying(
            IllegalTermsException.class,
            e -> assertThat(e.code()).isEqualTo("RESCHEDULE_NOT_SUPPORTED"));
  }
}
