package com.theroyal.loan.calculation;

import static com.theroyal.loan.calculation.PricingCalculatorTest.m;
import static com.theroyal.loan.calculation.ScheduleDatesTest.d;
import static com.theroyal.loan.calculation.TopupCalculatorTest.l1;
import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** "Reschedule for holiday" (D-51, D-112). */
class HolidayShiftTest {

  private static Optional<HolidayShift.Result> daily(
      List<InstallmentSnapshot> loan, LocalDate holiday, Set<LocalDate> holidays) {
    return HolidayShift.calculate(loan, LoanType.DAILY, CollectionDays.ALL, holiday, holidays);
  }

  /** 10 weekly installments of ₹500 from Monday 07-12-2026. */
  private static List<InstallmentSnapshot> weekly() {
    List<InstallmentSnapshot> out = new ArrayList<>();
    for (int k = 0; k < 10; k++) {
      out.add(
          new InstallmentSnapshot(
              k + 1, 1, k + 1, d("07-12-2026").plusWeeks(k), m("500.00"), List.of(), false, null));
    }
    return out;
  }

  @Test
  void dailyOpenInstallmentsFromTheHolidayMoveOneCollectionDay() {
    HolidayShift.Result r = daily(l1(61), d("05-02-2027"), Set.of()).orElseThrow();
    assertThat(r.conflict()).isNull();
    assertThat(r.moves()).hasSize(54);
    assertThat(r.moves().get(0))
        .isEqualTo(new HolidayShift.Move(67, 67, d("05-02-2027"), d("06-02-2027"), m("200.00")));
    assertThat(r.moves().get(53).newDate()).isEqualTo(d("31-03-2027"));
    assertThat(r.movedTotal()).isEqualByComparingTo("10800.00");
    assertThat(r.expectedEndDate()).isEqualTo(d("31-03-2027"));
    assertThat(r.lastInstallmentAmount()).isEqualByComparingTo("200.00");
  }

  @Test
  void aPaidHolidayChangesNothing() {
    assertThat(daily(l1(67), d("05-02-2027"), Set.of())).isEmpty();
    assertThat(daily(l1(61), d("01-04-2027"), Set.of())).isEmpty();
  }

  @Test
  void aPartPaidInstallmentMovesWhatIsStillOpen() {
    List<InstallmentSnapshot> loan = new ArrayList<>(l1(66));
    loan.set(66, loan.get(66).withPart(new InstallmentSnapshot.Part(d("04-02-2027"), m("50.00"))));
    HolidayShift.Result r = daily(loan, d("05-02-2027"), Set.of()).orElseThrow();
    assertThat(r.moves().get(0).amount()).isEqualByComparingTo("150.00");
    assertThat(r.movedTotal()).isEqualByComparingTo("10750.00");
  }

  @Test
  void otherHolidaysAndPaidDaysAreSkipped() {
    HolidayShift.Result r =
        daily(l1(61), d("05-02-2027"), Set.of(d("05-02-2027"), d("07-02-2027"))).orElseThrow();
    assertThat(r.moves().get(1).newDate()).isEqualTo(d("08-02-2027"));
    assertThat(r.expectedEndDate()).isEqualTo(d("01-04-2027"));

    // The last installment was paid in advance: it stays and its day is taken.
    List<InstallmentSnapshot> loan = new ArrayList<>(l1(61));
    loan.set(
        119, loan.get(119).withPart(new InstallmentSnapshot.Part(d("01-02-2027"), m("200.00"))));
    HolidayShift.Result paidEnd = daily(loan, d("05-02-2027"), Set.of()).orElseThrow();
    assertThat(paidEnd.moves()).hasSize(53);
    assertThat(paidEnd.moves().get(52))
        .isEqualTo(new HolidayShift.Move(119, 119, d("29-03-2027"), d("31-03-2027"), m("200.00")));
    assertThat(paidEnd.expectedEndDate()).isEqualTo(d("31-03-2027"));
  }

  @Test
  void weeklyMovesOnlyTheInstallmentOnTheHoliday() {
    HolidayShift.Result r =
        HolidayShift.calculate(weekly(), LoanType.WEEKLY, null, d("21-12-2026"), Set.of())
            .orElseThrow();
    assertThat(r.moves())
        .containsExactly(
            new HolidayShift.Move(3, 3, d("21-12-2026"), d("22-12-2026"), m("500.00")));
    assertThat(r.expectedEndDate()).isEqualTo(d("08-02-2027"));
    assertThat(r.lastInstallmentAmount()).isNull();
  }

  @Test
  void weeklyCannotMovePastTheNextInstallment() {
    Set<LocalDate> week = new java.util.HashSet<>();
    for (LocalDate x = d("21-12-2026"); !x.isAfter(d("28-12-2026")); x = x.plusDays(1)) {
      week.add(x);
    }
    HolidayShift.Result r =
        HolidayShift.calculate(weekly(), LoanType.WEEKLY, null, d("21-12-2026"), week)
            .orElseThrow();
    assertThat(r.conflict()).isEqualTo(HolidayShift.NEXT_DUE_CONFLICT);
    assertThat(r.moves()).isEmpty();
  }

  @Test
  void aMonthlyBulletMovesAndBecomesTheNewEnd() {
    List<InstallmentSnapshot> bullet =
        List.of(
            new InstallmentSnapshot(
                1, 1, 1, d("31-12-2026"), m("12000.00"), List.of(), false, null));
    HolidayShift.Result r =
        HolidayShift.calculate(
                bullet, LoanType.MONTHLY, null, d("31-12-2026"), Set.of(d("01-01-2027")))
            .orElseThrow();
    assertThat(r.moves().get(0).newDate()).isEqualTo(d("02-01-2027"));
    assertThat(r.expectedEndDate()).isEqualTo(d("02-01-2027"));
    assertThat(r.lastInstallmentAmount()).isEqualByComparingTo("12000.00");
  }
}
