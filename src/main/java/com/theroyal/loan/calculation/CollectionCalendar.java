package com.theroyal.loan.calculation;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.EnumSet;
import java.util.Set;

/**
 * Which days count as collection days for projecting completion and drawing extension rows: daily
 * loans use their collection weekdays, weekly loans the weekday of the first due date; holidays
 * known today are skipped (spec §6.5). Monthly loans are due on dates of the month, not on
 * weekdays: their calendar has no collection days, so it draws no extension rows and their
 * projected completion comes from the last unpaid installment instead (spec §6.5).
 *
 * <p>Daily loans skip a holiday. Weekly installments are never skipped, only moved (spec §4.3):
 * with {@code shiftsOffHolidays}, a regular day that is a holiday is replaced by the first
 * non-holiday day after it, exactly as the schedule moves the due date.
 */
public record CollectionCalendar(
    Set<DayOfWeek> weekdays, Set<LocalDate> holidays, boolean shiftsOffHolidays) {

  public CollectionCalendar {
    weekdays = Set.copyOf(weekdays);
    holidays = Set.copyOf(holidays);
  }

  public static CollectionCalendar daily(Set<DayOfWeek> collectionDays, Set<LocalDate> holidays) {
    return new CollectionCalendar(CollectionDays.validate(collectionDays), holidays, false);
  }

  public static CollectionCalendar weekly(LocalDate firstDueDate, Set<LocalDate> holidays) {
    return new CollectionCalendar(EnumSet.of(firstDueDate.getDayOfWeek()), holidays, true);
  }

  /** Monthly loans: no collection weekdays (see the class comment). */
  public static CollectionCalendar monthly(Set<LocalDate> holidays) {
    return new CollectionCalendar(Set.of(), holidays, false);
  }

  public boolean isCollectionDay(LocalDate date) {
    if (holidays.contains(date)) {
      return false;
    }
    if (weekdays.contains(date.getDayOfWeek())) {
      return true;
    }
    if (!shiftsOffHolidays) {
      return false;
    }
    // A regular day lost to a run of holidays moves to the first non-holiday day after the run.
    LocalDate d = date.minusDays(1);
    for (int i = 0; holidays.contains(d) && i <= ScheduleDates.MAX_HOLIDAY_SHIFT_DAYS; i++) {
      if (weekdays.contains(d.getDayOfWeek())) {
        return true;
      }
      d = d.minusDays(1);
    }
    return false;
  }

  public boolean isHoliday(LocalDate date) {
    return holidays.contains(date);
  }

  /** The first collection day strictly after {@code date}. */
  public LocalDate nextAfter(LocalDate date) {
    if (weekdays.isEmpty()) {
      throw new IllegalStateException("a monthly calendar has no collection days");
    }
    LocalDate d = date.plusDays(1);
    for (int i = 0; !isCollectionDay(d); i++) {
      if (i > ScheduleDates.MAX_DAILY_SPAN_DAYS) {
        throw new IllegalStateException("no collection day found");
      }
      d = d.plusDays(1);
    }
    return d;
  }

  /** The {@code k}-th collection day counted from {@code start} (inclusive), k ≥ 1. */
  public LocalDate nthFrom(LocalDate start, long k) {
    LocalDate d = isCollectionDay(start) ? start : nextAfter(start);
    for (long n = 1; n < k; n++) {
      d = nextAfter(d);
    }
    return d;
  }
}
