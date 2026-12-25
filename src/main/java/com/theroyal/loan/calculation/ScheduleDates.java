package com.theroyal.loan.calculation;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Installment due dates (spec §4.2–§4.4). Holidays are the ones known when the schedule is
 * generated; a holiday added later never changes an existing schedule.
 */
public final class ScheduleDates {

  /** A daily schedule may not stretch beyond this many calendar days (sanity bound, ~10 years). */
  static final int MAX_DAILY_SPAN_DAYS = 3660;

  /** A weekly/monthly due date may shift past at most this many consecutive holidays. */
  static final int MAX_HOLIDAY_SHIFT_DAYS = 31;

  private ScheduleDates() {}

  /**
   * Daily: walks forward from {@code firstDueDate}, keeping only collection days that are not
   * holidays, until {@code n} dates are found (spec §4.2). The first due date itself is skipped if
   * it is not a collection day.
   */
  public static List<LocalDate> daily(
      LocalDate firstDueDate, int n, Set<DayOfWeek> collectionDays, Set<LocalDate> holidays) {
    requireFirstDue(firstDueDate);
    Set<DayOfWeek> days = CollectionDays.validate(collectionDays);
    List<LocalDate> dates = new ArrayList<>(n);
    LocalDate d = firstDueDate;
    LocalDate limit = firstDueDate.plusDays(MAX_DAILY_SPAN_DAYS);
    while (dates.size() < n) {
      if (d.isAfter(limit)) {
        throw new IllegalTermsException(
            "installmentCount", "SCHEDULE_TOO_LONG", "the schedule would run for over 10 years");
      }
      if (days.contains(d.getDayOfWeek()) && !holidays.contains(d)) {
        dates.add(d);
      }
      d = d.plusDays(1);
    }
    return dates;
  }

  /**
   * Weekly: {@code due(k) = firstDueDate + 7(k−1)}; a due date on a holiday shifts to the next
   * non-holiday day, while the weekly anchor is kept (spec §4.3, TV-25).
   */
  public static List<LocalDate> weekly(LocalDate firstDueDate, int n, Set<LocalDate> holidays) {
    return shiftAll(weeklyAnchors(firstDueDate, n), holidays);
  }

  /** The weekly due dates before any holiday shift: {@code firstDueDate + 7(k−1)}. */
  public static List<LocalDate> weeklyAnchors(LocalDate firstDueDate, int n) {
    requireFirstDue(firstDueDate);
    List<LocalDate> anchors = new ArrayList<>(n);
    for (int k = 0; k < n; k++) {
      anchors.add(firstDueDate.plusWeeks(k));
    }
    return anchors;
  }

  /**
   * Monthly installments anchored to the first due date's day of month and clamped to the month end
   * (31-01 → 28-02 → 31-03); holidays shift forward (spec §4.4, TV-24).
   */
  public static List<LocalDate> monthly(LocalDate firstDueDate, int n, Set<LocalDate> holidays) {
    return shiftAll(monthlyAnchors(firstDueDate, n), holidays);
  }

  /** The monthly due dates before any holiday shift, clamped to the month end. */
  public static List<LocalDate> monthlyAnchors(LocalDate firstDueDate, int n) {
    requireFirstDue(firstDueDate);
    int anchorDay = firstDueDate.getDayOfMonth();
    YearMonth first = YearMonth.from(firstDueDate);
    List<LocalDate> anchors = new ArrayList<>(n);
    for (int k = 0; k < n; k++) {
      YearMonth month = first.plusMonths(k);
      anchors.add(month.atDay(Math.min(anchorDay, month.lengthOfMonth())));
    }
    return anchors;
  }

  private static List<LocalDate> shiftAll(List<LocalDate> anchors, Set<LocalDate> holidays) {
    List<LocalDate> dates = new ArrayList<>(anchors.size());
    for (LocalDate anchor : anchors) {
      dates.add(shift(anchor, last(dates), holidays));
    }
    return dates;
  }

  /** Monthly bullet: one due date {@code termDays} after disbursement, shifted off holidays. */
  public static LocalDate bullet(
      LocalDate disbursementDate, int termDays, Set<LocalDate> holidays) {
    if (disbursementDate == null) {
      throw new IllegalTermsException("disbursementDate", "REQUIRED", "is required");
    }
    if (termDays < 1 || termDays > 3660) {
      throw new IllegalTermsException("termDays", "OUT_OF_RANGE", "must be between 1 and 3660");
    }
    return shift(disbursementDate.plusDays(termDays), null, holidays);
  }

  /**
   * Custom plan: dates as entered, which must be strictly increasing. Custom dates are agreed one
   * by one, so they are not moved off holidays.
   */
  public static List<LocalDate> custom(List<LocalDate> dates) {
    if (dates == null || dates.isEmpty()) {
      throw new IllegalTermsException("installments", "REQUIRED", "add at least one installment");
    }
    for (int i = 0; i < dates.size(); i++) {
      if (dates.get(i) == null) {
        throw new IllegalTermsException(
            "installments[" + i + "].dueDate", "REQUIRED", "is required");
      }
      if (i > 0 && !dates.get(i).isAfter(dates.get(i - 1))) {
        throw new IllegalTermsException(
            "installments[" + i + "].dueDate",
            "DATES_NOT_INCREASING",
            "must be after the previous installment's date");
      }
    }
    return List.copyOf(dates);
  }

  /** Next non-holiday day on or after {@code anchor}, strictly after {@code previous}. */
  private static LocalDate shift(LocalDate anchor, LocalDate previous, Set<LocalDate> holidays) {
    LocalDate d = anchor;
    if (previous != null && !d.isAfter(previous)) {
      d = previous.plusDays(1);
    }
    for (int i = 0; holidays.contains(d); i++) {
      if (i >= MAX_HOLIDAY_SHIFT_DAYS) {
        throw new IllegalTermsException(
            "firstDueDate", "TOO_MANY_HOLIDAYS", "a due date falls in a long run of holidays");
      }
      d = d.plusDays(1);
    }
    return d;
  }

  private static LocalDate last(List<LocalDate> dates) {
    return dates.isEmpty() ? null : dates.get(dates.size() - 1);
  }

  private static void requireFirstDue(LocalDate firstDueDate) {
    if (firstDueDate == null) {
      throw new IllegalTermsException("firstDueDate", "REQUIRED", "is required");
    }
  }
}
