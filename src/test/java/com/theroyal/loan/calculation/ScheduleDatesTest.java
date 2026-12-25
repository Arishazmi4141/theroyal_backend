package com.theroyal.loan.calculation;

import static com.theroyal.loan.calculation.PricingCalculatorTest.assertTerms;
import static com.theroyal.loan.calculation.PricingCalculatorTest.m;
import static org.assertj.core.api.Assertions.assertThat;

import com.theroyal.loan.calculation.PricingCalculator.FlatInputMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Spec §4.2–§4.4 due dates, including TV-01, TV-05, TV-22, TV-24 and TV-25. */
class ScheduleDatesTest {

  static LocalDate d(String ddMmYyyy) {
    String[] p = ddMmYyyy.split("-");
    return LocalDate.of(Integer.parseInt(p[2]), Integer.parseInt(p[1]), Integer.parseInt(p[0]));
  }

  @Test
  void tv01_dailyAllSevenDays() {
    Pricing pricing = PricingCalculator.flatTotal(m("20000"), 120, FlatInputMode.TOTAL, m("24000"));
    Schedule s =
        Schedule.of(
            pricing, ScheduleDates.daily(d("01-12-2026"), 120, CollectionDays.ALL, Set.of()));
    assertThat(s.firstDueDate()).isEqualTo(d("01-12-2026"));
    assertThat(s.expectedEndDate()).isEqualTo(d("30-03-2027"));
    assertThat(s.lines()).hasSize(120);
    assertThat(s.lines().get(119).seq()).isEqualTo(120);
    assertThat(s.lines().get(119).amount()).isEqualByComparingTo("200.00");
  }

  @Test
  void tv05_dailySkipsHoliday() {
    List<LocalDate> dates =
        ScheduleDates.daily(d("01-12-2026"), 120, CollectionDays.ALL, Set.of(d("25-12-2026")));
    assertThat(dates).hasSize(120).doesNotContain(d("25-12-2026"));
    assertThat(dates.get(23)).isEqualTo(d("24-12-2026"));
    assertThat(dates.get(24)).isEqualTo(d("26-12-2026"));
    assertThat(dates.get(119)).isEqualTo(d("31-03-2027"));
  }

  @Test
  void dailyHonoursCollectionDays() {
    // 05-12-2026 is a Saturday; Monday–Saturday collection skips Sunday 06-12.
    Set<DayOfWeek> monToSat = EnumSet.range(DayOfWeek.MONDAY, DayOfWeek.SATURDAY);
    List<LocalDate> dates = ScheduleDates.daily(d("05-12-2026"), 3, monToSat, Set.of());
    assertThat(dates).containsExactly(d("05-12-2026"), d("07-12-2026"), d("08-12-2026"));
    // A first due date that is not a collection day moves to the next one.
    assertThat(ScheduleDates.daily(d("06-12-2026"), 1, monToSat, Set.of()))
        .containsExactly(d("07-12-2026"));
  }

  @Test
  void tv22_monthlyBullet() {
    assertThat(ScheduleDates.bullet(d("01-12-2026"), 30, Set.of())).isEqualTo(d("31-12-2026"));
    assertThat(ScheduleDates.bullet(d("01-12-2026"), 30, Set.of(d("31-12-2026"))))
        .isEqualTo(d("01-01-2027"));
  }

  @Test
  void tv24_monthlyAnchoredToMonthEnd() {
    assertThat(ScheduleDates.monthly(d("31-01-2027"), 3, Set.of()))
        .containsExactly(d("31-01-2027"), d("28-02-2027"), d("31-03-2027"));
    // Leap year: 29-02-2028.
    assertThat(ScheduleDates.monthly(d("30-01-2028"), 2, Set.of()))
        .containsExactly(d("30-01-2028"), d("29-02-2028"));
  }

  @Test
  void monthlyHolidayShiftsForward() {
    assertThat(ScheduleDates.monthly(d("15-01-2027"), 3, Set.of(d("15-02-2027"))))
        .containsExactly(d("15-01-2027"), d("16-02-2027"), d("15-03-2027"));
  }

  @Test
  void tv25_weeklyHolidayShiftKeepsAnchor() {
    Pricing pricing = PricingCalculator.flatTotal(m("10000"), 12, FlatInputMode.TOTAL, m("12000"));
    assertThat(pricing.installmentAmount()).isEqualByComparingTo("1000.00");
    List<LocalDate> dates = ScheduleDates.weekly(d("07-12-2026"), 12, Set.of(d("28-12-2026")));
    assertThat(dates.get(2)).isEqualTo(d("21-12-2026"));
    assertThat(dates.get(3)).isEqualTo(d("29-12-2026"));
    assertThat(dates.get(4)).isEqualTo(d("04-01-2027"));
    assertThat(Schedule.of(pricing, dates).expectedEndDate()).isEqualTo(d("22-02-2027"));
  }

  @Test
  void weeklyDatesStayStrictlyIncreasingThroughALongHolidayRun() {
    Set<LocalDate> holidays =
        Set.of(
            d("07-12-2026"),
            d("08-12-2026"),
            d("09-12-2026"),
            d("10-12-2026"),
            d("11-12-2026"),
            d("12-12-2026"),
            d("13-12-2026"),
            d("14-12-2026"));
    List<LocalDate> dates = ScheduleDates.weekly(d("07-12-2026"), 2, holidays);
    assertThat(dates).containsExactly(d("15-12-2026"), d("16-12-2026"));
  }

  @Test
  void customDatesMustIncrease() {
    assertThat(ScheduleDates.custom(List.of(d("01-01-2027"), d("15-01-2027")))).hasSize(2);
    assertTerms(
        () -> ScheduleDates.custom(List.of(d("15-01-2027"), d("15-01-2027"))),
        "installments[1].dueDate",
        "DATES_NOT_INCREASING");
  }

  @Test
  void rejectsImpossibleSchedules() {
    assertTerms(
        () -> ScheduleDates.daily(d("01-12-2026"), 3, Set.of(), Set.of()),
        "collectionDays",
        "REQUIRED");
    assertTerms(
        () -> ScheduleDates.daily(null, 3, CollectionDays.ALL, Set.of()),
        "firstDueDate",
        "REQUIRED");
    assertTerms(
        () -> ScheduleDates.bullet(d("01-12-2026"), 0, Set.of()), "termDays", "OUT_OF_RANGE");
  }

  @Test
  void collectionDaysRoundTrip() {
    assertThat(CollectionDays.format(CollectionDays.ALL)).isEqualTo("MON,TUE,WED,THU,FRI,SAT,SUN");
    assertThat(CollectionDays.format(List.of(DayOfWeek.FRIDAY, DayOfWeek.MONDAY)))
        .isEqualTo("MON,FRI");
    assertThat(CollectionDays.parse("MON,FRI")).containsExactly(DayOfWeek.MONDAY, DayOfWeek.FRIDAY);
    assertThat(CollectionDays.parse(CollectionDays.format(CollectionDays.ALL)))
        .isEqualTo(CollectionDays.ALL);
  }
}
