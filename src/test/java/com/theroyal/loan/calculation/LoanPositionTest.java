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

/** Spec §5–§7 with loan L1: test vectors TV-06..TV-15 and TV-21 (docs/05 §17). */
class LoanPositionTest {

  /** L1: P₀ 20,000, T 24,000, 120 × 200 from 01-12-2026, all 7 days, no holidays, g = 3. */
  static final class L1 {
    final Schedule schedule;
    final List<List<InstallmentSnapshot.Part>> parts = new ArrayList<>();
    final Map<LocalDate, BigDecimal> payments = new HashMap<>();
    final CollectionCalendar calendar;
    BigDecimal collected = m("0.00");
    List<FifoAllocator.Take> lastTakes = List.of();

    L1(Set<LocalDate> holidays) {
      calendar = CollectionCalendar.daily(CollectionDays.ALL, holidays);
      Pricing pricing =
          PricingCalculator.flatTotal(m("20000"), 120, FlatInputMode.TOTAL, m("24000"));
      schedule =
          Schedule.of(
              pricing, ScheduleDates.daily(d("01-12-2026"), 120, CollectionDays.ALL, holidays));
      schedule.lines().forEach(l -> parts.add(new ArrayList<>()));
    }

    L1() {
      this(Set.of());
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

    /** Records a payment with oldest-first allocation, as the collection service will. */
    L1 pay(String date, String amount) {
      LocalDate pd = d(date);
      BigDecimal x = m(amount);
      List<FifoAllocator.OpenInstallment> open =
          snapshots().stream()
              .map(s ->
                  new FifoAllocator.OpenInstallment(
                      s.id(), s.dueDate(), s.seq(), s.expected(), s.allocated()))
              .toList();
      lastTakes = FifoAllocator.allocate(open, x);
      for (FifoAllocator.Take t : lastTakes) {
        parts.get((int) t.installmentId() - 1).add(new InstallmentSnapshot.Part(pd, t.amount()));
      }
      payments.merge(pd, x, BigDecimal::add);
      collected = collected.add(x);
      return this;
    }

    /** Pays every installment on its due date up to and including {@code last}. */
    L1 payOnTimeThrough(String last) {
      for (Schedule.Line l : schedule.lines()) {
        if (l.dueDate().isAfter(d(last))) {
          break;
        }
        pay(fmt(l.dueDate()), l.amount().toPlainString());
      }
      return this;
    }

    LoanPosition position(String asOf) {
      return LoanPositionCalculator.calculate(
          new LoanPositionCalculator.Input(
              LoanType.DAILY,
              m("20000.00"),
              m("24000.00"),
              collected,
              m("0.00"),
              m("0.00"),
              m("200.00"),
              d("01-12-2026"),
              schedule.expectedEndDate(),
              3,
              calendar,
              snapshots(),
              payments.keySet()),
          d(asOf));
    }

    InstallmentStatusRules.Evaluation status(int seq, String asOf) {
      return InstallmentStatusRules.evaluate(snapshots().get(seq - 1), d(asOf), 3);
    }

    List<CalendarRow> calendar(String asOf, String from, String to) {
      LoanPosition p = position(asOf);
      return CalendarBuilder.build(
          new CalendarBuilder.Input(
              snapshots(),
              payments,
              calendar,
              m("24000.00"),
              m("0.00"),
              m("200.00"),
              d("01-12-2026"),
              schedule.expectedEndDate(),
              p.projectedCompletionDate(),
              3,
              false),
          d(asOf),
          from == null ? null : d(from),
          to == null ? null : d(to));
    }

    static String fmt(LocalDate date) {
      return String.format(
          "%02d-%02d-%04d", date.getDayOfMonth(), date.getMonthValue(), date.getYear());
    }
  }

  @Test
  void newLoanIsCurrentAndProjectsToTheContractEnd() {
    LoanPosition p = new L1().position("30-11-2026");
    assertThat(p.totalOutstanding()).isEqualByComparingTo("24000.00");
    assertThat(p.principalOutstanding()).isEqualByComparingTo("20000.00");
    assertThat(p.interestOutstanding()).isEqualByComparingTo("4000.00");
    assertThat(p.arrears()).isEqualByComparingTo("0");
    assertThat(p.delinquency()).isEqualTo(DelinquencyState.CURRENT);
    assertThat(p.projectedCompletionDate()).isEqualTo(d("30-03-2027"));
    // Zero amounts keep the money scale, so the API writes "0.00", never "0".
    assertThat(p.interestRecognized().toPlainString()).isEqualTo("0.00");
    assertThat(p.principalRecovered().toPlainString()).isEqualTo("0.00");
    assertThat(p.arrears().toPlainString()).isEqualTo("0.00");
  }

  @Test
  void tv06_missedDayStaysPending() {
    L1 l = new L1().pay("01-12-2026", "200").pay("02-12-2026", "200");
    LoanPosition p = l.position("04-12-2026");
    assertThat(l.status(3, "04-12-2026").status()).isEqualTo(InstallmentStatus.MISSED);
    assertThat(p.arrears()).isEqualByComparingTo("200.00");
    assertThat(p.dueToday()).isEqualByComparingTo("400.00");
    assertThat(p.daysPastDue()).isEqualTo(1);
    assertThat(p.totalOutstanding()).isEqualByComparingTo("23600.00");
    assertThat(p.projectedCompletionDate()).isEqualTo(d("31-03-2027"));
    assertThat(p.delinquency()).isEqualTo(DelinquencyState.CURRENT);
  }

  @Test
  void tv07_nextPaymentClearsTheMissedDayFirst() {
    L1 l = new L1().pay("01-12-2026", "200").pay("02-12-2026", "200").pay("04-12-2026", "400");
    assertThat(l.lastTakes)
        .extracting(FifoAllocator.Take::installmentId, t -> t.amount().toPlainString())
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(3L, "200.00"),
            org.assertj.core.groups.Tuple.tuple(4L, "200.00"));
    InstallmentStatusRules.Evaluation third = l.status(3, "04-12-2026");
    assertThat(third.status()).isEqualTo(InstallmentStatus.MISSED);
    assertThat(third.clearedOn()).isEqualTo(d("04-12-2026"));
    assertThat(l.status(4, "04-12-2026").status()).isEqualTo(InstallmentStatus.PAID);
    LoanPosition p = l.position("04-12-2026");
    assertThat(p.arrears()).isEqualByComparingTo("0");
    assertThat(p.projectedCompletionDate()).isEqualTo(d("30-03-2027"));
  }

  @Test
  void tv08_tv09_partialDay() {
    L1 l = new L1().payOnTimeThrough("04-12-2026").pay("05-12-2026", "100");
    assertThat(l.status(5, "06-12-2026").status()).isEqualTo(InstallmentStatus.PARTIAL);
    LoanPosition p = l.position("06-12-2026");
    assertThat(p.arrears()).isEqualByComparingTo("100.00");
    assertThat(p.dueToday()).isEqualByComparingTo("300.00");

    l.pay("06-12-2026", "300");
    InstallmentStatusRules.Evaluation fifth = l.status(5, "06-12-2026");
    assertThat(fifth.status()).isEqualTo(InstallmentStatus.PARTIAL);
    assertThat(fifth.clearedOn()).isEqualTo(d("06-12-2026"));
    assertThat(l.status(6, "06-12-2026").status()).isEqualTo(InstallmentStatus.PAID);
  }

  @Test
  void tv10_advancePayment() {
    L1 l = new L1().payOnTimeThrough("10-12-2026");
    assertThat(l.collected).isEqualByComparingTo("2000.00");
    l.pay("11-12-2026", "1000");
    for (int seq = 11; seq <= 15; seq++) {
      assertThat(l.status(seq, "11-12-2026").status()).isEqualTo(InstallmentStatus.PAID);
    }
    assertThat(l.status(11, "11-12-2026").advance()).isFalse();
    for (int seq = 12; seq <= 15; seq++) {
      assertThat(l.status(seq, "11-12-2026").advance()).isTrue();
    }
    LoanPosition p = l.position("11-12-2026");
    assertThat(p.totalOutstanding()).isEqualByComparingTo("21000.00");
    assertThat(p.projectedCompletionDate()).isEqualTo(d("26-03-2027"));
  }

  @Test
  void tv11_tv12_tv13_principalFirst() {
    PrincipalFirst.Split s11 = PrincipalFirst.split(m("20000"), m("19900"), m("20200"));
    assertThat(s11.principal()).isEqualByComparingTo("100.00");
    assertThat(s11.interest()).isEqualByComparingTo("200.00");

    PrincipalFirst.Split s12 = PrincipalFirst.split(m("20000"), m("20000"), m("20200"));
    assertThat(s12.principal()).isEqualByComparingTo("0");
    assertThat(s12.interest()).isEqualByComparingTo("200.00");

    // TV-13: reversing a 200 payment at C = 20,200.
    PrincipalFirst.Split s13 = PrincipalFirst.split(m("20000"), m("20200"), m("20000"));
    assertThat(s13.principal()).isEqualByComparingTo("0");
    assertThat(s13.interest()).isEqualByComparingTo("-200.00");

    // The deltas always add up to the change in collections.
    for (String[] c : new String[][] {{"0", "24000"}, {"19999.99", "20000.01"}, {"23000", "500"}}) {
      PrincipalFirst.Split s = PrincipalFirst.split(m("20000"), m(c[0]), m(c[1]));
      assertThat(s.principal().add(s.interest())).isEqualByComparingTo(m(c[1]).subtract(m(c[0])));
    }
  }

  @Test
  void tv14_overdueAfterGrace() {
    L1 l = new L1().payOnTimeThrough("06-12-2026");
    assertThat(l.status(7, "10-12-2026").status()).isEqualTo(InstallmentStatus.MISSED);
    assertThat(l.position("10-12-2026").delinquency()).isEqualTo(DelinquencyState.CURRENT);
    assertThat(l.status(7, "11-12-2026").status()).isEqualTo(InstallmentStatus.OVERDUE);
    assertThat(l.position("11-12-2026").delinquency()).isEqualTo(DelinquencyState.IN_ARREARS);
  }

  @Test
  void tv15_pastMaturityStaysActiveWithExtensionRows() {
    L1 l = new L1();
    // Everything paid on time except two days (05-12 and 06-12), so 400 remains on 31-03-2027.
    for (Schedule.Line line : l.schedule.lines()) {
      if (line.seq() != 5 && line.seq() != 6) {
        l.pay(L1.fmt(line.dueDate()), "200");
      }
    }
    LoanPosition p = l.position("31-03-2027");
    assertThat(p.totalOutstanding()).isEqualByComparingTo("400.00");
    assertThat(p.delinquency()).isEqualTo(DelinquencyState.PAST_MATURITY);
    assertThat(p.projectedCompletionDate()).isEqualTo(d("01-04-2027"));

    List<CalendarRow> tail = l.calendar("31-03-2027", "29-03-2027", null);
    assertThat(tail)
        .extracting(CalendarRow::date, CalendarRow::kind)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(d("29-03-2027"), CalendarRow.Kind.INSTALLMENT),
            org.assertj.core.groups.Tuple.tuple(d("30-03-2027"), CalendarRow.Kind.INSTALLMENT),
            org.assertj.core.groups.Tuple.tuple(d("31-03-2027"), CalendarRow.Kind.EXTENSION),
            org.assertj.core.groups.Tuple.tuple(d("01-04-2027"), CalendarRow.Kind.EXTENSION));
    assertThat(tail.get(2).expected()).isEqualByComparingTo("200.00");
    assertThat(tail.get(1).runningOutstanding()).isEqualByComparingTo("400.00");
  }

  @Test
  void tv21_paymentAboveOutstandingCannotBeAllocated() {
    L1 l = new L1();
    for (Schedule.Line line : l.schedule.lines()) {
      if (line.seq() < 119) {
        l.pay(L1.fmt(line.dueDate()), "200");
      }
    }
    assertThat(l.position("28-03-2027").totalOutstanding()).isEqualByComparingTo("400.00");
    assertThatThrownBy(() -> l.pay("28-03-2027", "500"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  @Test
  void calendarShowsReceivedMoneyHolidaysAndClearedLabels() {
    L1 l = new L1(Set.of(d("25-12-2026"))).pay("01-12-2026", "200").pay("03-12-2026", "400");
    List<CalendarRow> rows = l.calendar("03-12-2026", "01-12-2026", "03-12-2026");
    assertThat(rows).hasSize(3);
    assertThat(rows.get(1).status()).isEqualTo(InstallmentStatus.MISSED);
    assertThat(rows.get(1).clearedOn()).isEqualTo(d("03-12-2026"));
    assertThat(rows.get(1).receivedThatDay()).isEqualByComparingTo("0");
    assertThat(rows.get(2).receivedThatDay()).isEqualByComparingTo("400.00");
    assertThat(rows.get(2).runningOutstanding()).isEqualByComparingTo("23400.00");

    List<CalendarRow> december = l.calendar("03-12-2026", "24-12-2026", "26-12-2026");
    assertThat(december)
        .extracting(CalendarRow::kind)
        .containsExactly(
            CalendarRow.Kind.INSTALLMENT, CalendarRow.Kind.HOLIDAY, CalendarRow.Kind.INSTALLMENT);
  }

  @Test
  void aCancelledLoanOwesNothing() {
    LoanPosition p = LoanPositionCalculator.cancelled(d("20-12-2026"), d("10-04-2027"));
    assertThat(p.totalOutstanding()).isEqualByComparingTo("0");
    assertThat(p.totalOutstanding().scale()).isEqualTo(2);
    assertThat(p.principalOutstanding()).isEqualByComparingTo("0");
    assertThat(p.interestOutstanding()).isEqualByComparingTo("0");
    assertThat(p.arrears()).isEqualByComparingTo("0");
    assertThat(p.dueToday()).isEqualByComparingTo("0");
    assertThat(p.daysPastDue()).isZero();
    assertThat(p.missedInstallments()).isZero();
    assertThat(p.delinquency()).isEqualTo(DelinquencyState.CURRENT);
    assertThat(p.projectedCompletionDate()).isEqualTo(d("10-04-2027"));
  }
}
