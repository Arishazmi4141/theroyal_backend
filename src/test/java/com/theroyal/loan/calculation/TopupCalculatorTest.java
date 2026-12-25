package com.theroyal.loan.calculation;

import static com.theroyal.loan.calculation.PricingCalculatorTest.m;
import static com.theroyal.loan.calculation.ScheduleDatesTest.d;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Spec §8 top-up segment, TV-16. */
class TopupCalculatorTest {

  /** L1 (TV-01): 120 × ₹200 daily from 01-12-2026, the first {@code paid} fully paid on time. */
  static List<InstallmentSnapshot> l1(int paid) {
    List<LocalDate> dates = ScheduleDates.daily(d("01-12-2026"), 120, CollectionDays.ALL, Set.of());
    List<InstallmentSnapshot> out = new ArrayList<>();
    for (int k = 0; k < 120; k++) {
      LocalDate due = dates.get(k);
      List<InstallmentSnapshot.Part> parts =
          k < paid ? List.of(new InstallmentSnapshot.Part(due, m("200.00"))) : List.of();
      out.add(new InstallmentSnapshot(k + 1, 1, k + 1, due, m("200.00"), parts, false, null));
    }
    return out;
  }

  static final TopupCalculator.Calendar DAILY =
      new TopupCalculator.Calendar(LoanType.DAILY, d("01-12-2026"), CollectionDays.ALL, Set.of());

  @Test
  void tv16_combinedSegmentAfterEffectiveDate() {
    TopupCalculator.Segment s =
        TopupCalculator.calculate(
            l1(61),
            new TopupCalculator.Terms(m("5000"), m("1000"), m("200"), d("30-01-2027")),
            DAILY);
    assertThat(s.keptCount()).isEqualTo(61);
    assertThat(s.supersededIds()).hasSize(59).startsWith(62L).endsWith(120L);
    assertThat(s.futureUnpaid()).isEqualByComparingTo("11800.00");
    assertThat(s.segmentTotal()).isEqualByComparingTo("17800.00");
    assertThat(s.count()).isEqualTo(89);
    assertThat(s.firstDueDate()).isEqualTo(d("31-01-2027"));
    assertThat(s.expectedEndDate()).isEqualTo(d("29-04-2027"));
    assertThat(s.lastInstallmentAmount()).isEqualByComparingTo("200.00");
    assertThat(s.lines().get(0).seq()).isEqualTo(62);
    assertThat(s.lines().get(88).seq()).isEqualTo(150);
    BigDecimal sum =
        s.lines().stream().map(Schedule.Line::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
    assertThat(sum).isEqualByComparingTo("17800.00");
  }

  @Test
  void remainderGoesOnTheLastInstallment() {
    TopupCalculator.Segment s =
        TopupCalculator.calculate(
            l1(61),
            new TopupCalculator.Terms(m("5000"), m("1050"), m("200"), d("30-01-2027")),
            DAILY);
    assertThat(s.segmentTotal()).isEqualByComparingTo("17850.00");
    assertThat(s.count()).isEqualTo(90);
    assertThat(s.lastInstallmentAmount()).isEqualByComparingTo("50.00");
  }

  @Test
  void advancePaidOnAFutureInstallmentReducesTheSegment() {
    List<InstallmentSnapshot> loan = new ArrayList<>(l1(61));
    InstallmentSnapshot advance = loan.get(61); // seq 62, due 31-01-2027, ₹150 paid early
    loan.set(61, advance.withPart(new InstallmentSnapshot.Part(d("30-01-2027"), m("150.00"))));
    TopupCalculator.Segment s =
        TopupCalculator.calculate(
            loan,
            new TopupCalculator.Terms(m("5000"), m("1000"), m("200"), d("30-01-2027")),
            DAILY);
    assertThat(s.supersededIds()).contains(62L);
    assertThat(s.futureUnpaid()).isEqualByComparingTo("11650.00");
    assertThat(s.segmentTotal()).isEqualByComparingTo("17650.00");
  }

  @Test
  void arrearsStayAndHolidaysAreSkipped() {
    // only 50 paid: installments 51..61 are arrears due on or before E and are kept
    TopupCalculator.Calendar cal =
        new TopupCalculator.Calendar(
            LoanType.DAILY, d("01-12-2026"), CollectionDays.ALL, Set.of(d("31-01-2027")));
    TopupCalculator.Segment s =
        TopupCalculator.calculate(
            l1(50), new TopupCalculator.Terms(m("5000"), m("0"), m("200"), d("30-01-2027")), cal);
    assertThat(s.keptCount()).isEqualTo(61);
    assertThat(s.futureUnpaid()).isEqualByComparingTo("11800.00");
    assertThat(s.firstDueDate()).isEqualTo(d("01-02-2027"));
  }

  @Test
  void alreadySupersededRowsAreIgnoredAndSeqContinues() {
    List<InstallmentSnapshot> loan = new ArrayList<>();
    loan.add(snap(1, 1, d("01-12-2026"), "200.00", false));
    loan.add(snap(2, 2, d("02-12-2026"), "200.00", true));
    loan.add(snap(3, 5, d("02-12-2026"), "300.00", false));
    loan.add(snap(4, 6, d("03-12-2026"), "300.00", false));
    TopupCalculator.Segment s =
        TopupCalculator.calculate(
            loan,
            new TopupCalculator.Terms(m("1000"), m("0"), m("500"), d("02-12-2026")),
            new TopupCalculator.Calendar(
                LoanType.DAILY, d("01-12-2026"), CollectionDays.ALL, Set.of()));
    assertThat(s.supersededIds()).containsExactly(4L);
    assertThat(s.keptCount()).isEqualTo(2);
    assertThat(s.segmentTotal()).isEqualByComparingTo("1300.00");
    assertThat(s.lines().get(0).seq()).isEqualTo(6);
    assertThat(s.count()).isEqualTo(3);
    assertThat(s.lastInstallmentAmount()).isEqualByComparingTo("300.00");
  }

  @Test
  void weeklySegmentStartsOnTheNextAnchorAndShiftsHolidays() {
    LocalDate first = d("07-12-2026"); // Monday
    assertThat(TopupCalculator.nextWeeklyAnchor(first, d("20-12-2026"))).isEqualTo(d("21-12-2026"));
    assertThat(TopupCalculator.nextWeeklyAnchor(first, d("21-12-2026"))).isEqualTo(d("28-12-2026"));
    assertThat(TopupCalculator.nextWeeklyAnchor(first, d("01-12-2026"))).isEqualTo(first);

    List<InstallmentSnapshot> loan = new ArrayList<>();
    List<LocalDate> due = ScheduleDates.weekly(first, 10, Set.of());
    for (int k = 0; k < 10; k++) {
      loan.add(snap(k + 1, k + 1, due.get(k), "1200.00", false));
    }
    TopupCalculator.Segment s =
        TopupCalculator.calculate(
            loan,
            new TopupCalculator.Terms(m("3000"), m("600"), m("1200"), d("20-12-2026")),
            new TopupCalculator.Calendar(
                LoanType.WEEKLY, first, CollectionDays.ALL, Set.of(d("21-12-2026"))));
    assertThat(s.keptCount()).isEqualTo(2);
    assertThat(s.futureUnpaid()).isEqualByComparingTo("9600.00");
    assertThat(s.count()).isEqualTo(11);
    assertThat(s.firstDueDate()).isEqualTo(d("22-12-2026"));
    assertThat(s.lines().get(1).dueDate()).isEqualTo(d("28-12-2026"));
  }

  @Test
  void monthlyLoansAreNotToppedUp() {
    assertThatThrownBy(() ->
            TopupCalculator.calculate(
                List.of(snap(1, 1, d("01-01-2027"), "12000.00", false)),
                new TopupCalculator.Terms(m("1000"), m("0"), m("1000"), d("15-12-2026")),
                new TopupCalculator.Calendar(
                    LoanType.MONTHLY, d("01-01-2027"), CollectionDays.ALL, Set.of())))
        .isInstanceOfSatisfying(
            IllegalTermsException.class,
            e -> assertThat(e.code()).isEqualTo("TOPUP_NOT_SUPPORTED"));
  }

  @Test
  void invalidTermsAreRefused() {
    assertThatThrownBy(() ->
            TopupCalculator.calculate(
                l1(61),
                new TopupCalculator.Terms(m("5000"), m("0"), m("1"), d("30-01-2027")),
                DAILY))
        .isInstanceOfSatisfying(
            IllegalTermsException.class,
            e -> {
              assertThat(e.field()).isEqualTo("installmentAmount");
              assertThat(e.code()).isEqualTo("SCHEDULE_TOO_LONG");
            });
    assertThatThrownBy(() ->
            TopupCalculator.calculate(
                l1(61),
                new TopupCalculator.Terms(m("0"), m("0"), m("200"), d("30-01-2027")),
                DAILY))
        .isInstanceOfSatisfying(
            IllegalTermsException.class, e -> assertThat(e.field()).isEqualTo("amount"));
  }

  static InstallmentSnapshot snap(
      long id, int seq, LocalDate due, String expected, boolean superseded) {
    return new InstallmentSnapshot(id, 1, seq, due, m(expected), List.of(), superseded, null);
  }
}
