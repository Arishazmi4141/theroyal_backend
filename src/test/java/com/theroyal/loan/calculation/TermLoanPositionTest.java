package com.theroyal.loan.calculation;

import static com.theroyal.loan.calculation.PricingCalculatorTest.m;
import static com.theroyal.loan.calculation.ScheduleDatesTest.d;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theroyal.loan.calculation.PricingCalculator.FlatInputMode;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Weekly and monthly positions and calendars (spec §4.3, §4.4, §6.5; TV-22, TV-25). */
class TermLoanPositionTest {

  /** A loan of any type: its schedule, payments allocated oldest first, and its calendar. */
  static final class Loan {
    final LoanType type;
    final Schedule schedule;
    final CollectionCalendar calendar;
    final int grace;
    final List<List<InstallmentSnapshot.Part>> parts = new ArrayList<>();
    final Map<LocalDate, BigDecimal> payments = new HashMap<>();
    BigDecimal collected = m("0.00");

    Loan(LoanType type, Schedule schedule, CollectionCalendar calendar, int grace) {
      this.type = type;
      this.schedule = schedule;
      this.calendar = calendar;
      this.grace = grace;
      schedule.lines().forEach(l -> parts.add(new ArrayList<>()));
    }

    List<InstallmentSnapshot> snapshots() {
      List<InstallmentSnapshot> list = new ArrayList<>();
      for (Schedule.Line l : schedule.lines()) {
        list.add(
            new InstallmentSnapshot(
                l.seq(), 1, l.seq(), l.dueDate(), l.amount(), parts.get(l.seq() - 1), false, null));
      }
      return list;
    }

    /** Pays oldest first and returns this payment's principal-first split. */
    PrincipalFirst.Split pay(String date, String amount) {
      BigDecimal x = m(amount);
      List<FifoAllocator.OpenInstallment> open =
          snapshots().stream()
              .map(s ->
                  new FifoAllocator.OpenInstallment(
                      s.id(), s.dueDate(), s.seq(), s.expected(), s.allocated()))
              .toList();
      for (FifoAllocator.Take t : FifoAllocator.allocate(open, x)) {
        parts
            .get((int) t.installmentId() - 1)
            .add(new InstallmentSnapshot.Part(d(date), t.amount()));
      }
      payments.merge(d(date), x, BigDecimal::add);
      BigDecimal before = collected;
      collected = collected.add(x);
      return PrincipalFirst.split(schedule.pricing().principal(), before, collected);
    }

    LoanPosition position(String asOf) {
      return LoanPositionCalculator.calculate(
          new LoanPositionCalculator.Input(
              type,
              schedule.pricing().principal(),
              schedule.pricing().totalPayable(),
              collected,
              m("0.00"),
              m("0.00"),
              schedule.pricing().installmentAmount(),
              schedule.firstDueDate(),
              schedule.expectedEndDate(),
              grace,
              calendar,
              snapshots(),
              payments.keySet()),
          d(asOf));
    }

    List<CalendarRow> calendarRows(String asOf) {
      LoanPosition p = position(asOf);
      return CalendarBuilder.build(
          new CalendarBuilder.Input(
              snapshots(),
              payments,
              calendar,
              schedule.pricing().totalPayable(),
              m("0.00"),
              schedule.pricing().installmentAmount(),
              schedule.firstDueDate(),
              schedule.expectedEndDate(),
              p.projectedCompletionDate(),
              grace,
              false),
          d(asOf),
          null,
          null);
    }
  }

  /** TV-22: ₹10,000 → ₹12,000, disbursed 01-12-2026, bullet after 30 days, grace 7. */
  static Loan tv22() {
    Schedule s =
        Schedule.of(
            PricingCalculator.fixedTotal(m("10000"), m("12000"), 1),
            List.of(ScheduleDates.bullet(d("01-12-2026"), 30, Set.of())));
    return new Loan(LoanType.MONTHLY, s, CollectionCalendar.monthly(Set.of()), 7);
  }

  /** TV-25: ₹10,000 → ₹12,000, 12 weeks from Monday 07-12-2026, holiday Monday 28-12-2026. */
  static Loan tv25() {
    Set<LocalDate> holidays = Set.of(d("28-12-2026"));
    Schedule s =
        Schedule.of(
            PricingCalculator.flatTotal(m("10000"), 12, FlatInputMode.TOTAL, m("12000")),
            ScheduleDates.weekly(d("07-12-2026"), 12, holidays));
    return new Loan(LoanType.WEEKLY, s, CollectionCalendar.weekly(d("07-12-2026"), holidays), 3);
  }

  @Test
  void tv22MonthlyBulletPartPaidThenSettledPrincipalFirst() {
    Loan loan = tv22();
    assertThat(loan.schedule.expectedEndDate()).isEqualTo(d("31-12-2026"));

    PrincipalFirst.Split first = loan.pay("20-12-2026", "5000.00");
    assertThat(first.principal()).isEqualByComparingTo("5000.00");
    assertThat(first.interest()).isEqualByComparingTo("0.00");

    // 05-01-2027, before paying: 5 days past due, still within the 7 grace days.
    LoanPosition p = loan.position("05-01-2027");
    assertThat(p.daysPastDue()).isEqualTo(5);
    assertThat(p.arrears()).isEqualByComparingTo("7000.00");
    assertThat(p.delinquency()).isEqualTo(DelinquencyState.PAST_MATURITY);
    assertThat(p.projectedCompletionDate()).isEqualTo(d("05-01-2027"));
    assertThat(
            InstallmentStatusRules.evaluate(loan.snapshots().get(0), d("05-01-2027"), 7).status())
        .isEqualTo(InstallmentStatus.PARTIAL);

    PrincipalFirst.Split second = loan.pay("05-01-2027", "7000.00");
    assertThat(second.principal()).isEqualByComparingTo("5000.00");
    assertThat(second.interest()).isEqualByComparingTo("2000.00");
    LoanPosition done = loan.position("05-01-2027");
    assertThat(done.totalOutstanding()).isEqualByComparingTo("0.00");
    assertThat(done.interestRecognized()).isEqualByComparingTo("2000.00");
    assertThat(done.projectedCompletionDate()).isEqualTo(d("05-01-2027"));
  }

  @Test
  void aMonthlyLoanPastMaturityHasNoExtensionRows() {
    Loan loan = tv22();
    loan.pay("20-12-2026", "5000.00");
    List<CalendarRow> rows = loan.calendarRows("20-01-2027");
    assertThat(rows)
        .extracting(CalendarRow::kind)
        .containsExactly(CalendarRow.Kind.PAYMENT_ONLY, CalendarRow.Kind.INSTALLMENT);
    assertThat(loan.position("20-01-2027").projectedCompletionDate()).isEqualTo(d("20-01-2027"));
    assertThat(CollectionCalendar.monthly(Set.of()).isCollectionDay(d("31-12-2026"))).isFalse();
    assertThatThrownBy(() -> CollectionCalendar.monthly(Set.of()).nextAfter(d("31-12-2026")))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void tv25WeeklyHolidayShiftsAndTheProjectionFollowsTheShiftedDay() {
    Loan loan = tv25();
    assertThat(ScheduleDates.weeklyAnchors(d("07-12-2026"), 12).get(3)).isEqualTo(d("28-12-2026"));
    assertThat(loan.schedule.lines().get(3).dueDate()).isEqualTo(d("29-12-2026"));
    assertThat(loan.schedule.lines().get(4).dueDate()).isEqualTo(d("04-01-2027"));
    assertThat(loan.schedule.expectedEndDate()).isEqualTo(d("22-02-2027"));

    // The moved Tuesday is a collection day; the holiday Monday and the next Tuesday are not.
    assertThat(loan.calendar.isCollectionDay(d("29-12-2026"))).isTrue();
    assertThat(loan.calendar.isCollectionDay(d("28-12-2026"))).isFalse();
    assertThat(loan.calendar.isCollectionDay(d("05-01-2027"))).isFalse();

    // Paid on time: the projection equals the contract end despite the holiday (spec §6.5).
    loan.pay("07-12-2026", "1000.00");
    assertThat(loan.position("08-12-2026").projectedCompletionDate()).isEqualTo(d("22-02-2027"));

    // One week missed: the projection moves out by exactly one collection week.
    LoanPosition missed = loan.position("15-12-2026");
    assertThat(missed.arrears()).isEqualByComparingTo("1000.00");
    assertThat(missed.daysPastDue()).isEqualTo(1);
    assertThat(missed.projectedCompletionDate()).isEqualTo(d("01-03-2027"));
  }

  @Test
  void tv23MonthlyRateInstallmentsAndTv24MonthEndAnchoring() {
    Pricing pricing = PricingCalculator.monthlyRate(m("10000"), m("3"), 3, 3);
    List<LocalDate> dates = ScheduleDates.monthly(d("31-01-2027"), 3, Set.of());
    Schedule s = Schedule.of(pricing, dates);
    assertThat(s.lines())
        .extracting(Schedule.Line::amount)
        .usingElementComparator(BigDecimal::compareTo)
        .containsExactly(m("3633.33"), m("3633.33"), m("3633.34"));
    assertThat(dates).containsExactly(d("31-01-2027"), d("28-02-2027"), d("31-03-2027"));
    assertThat(ScheduleDates.monthlyAnchors(d("31-01-2027"), 3)).isEqualTo(dates);
  }
}
