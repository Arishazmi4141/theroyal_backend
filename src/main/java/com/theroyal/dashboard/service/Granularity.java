package com.theroyal.dashboard.service;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.TemporalAdjusters;

/** Chart buckets. Weeks start on Monday (ISO, as PostgreSQL's {@code date_trunc('week')}). */
public enum Granularity {
  DAY,
  WEEK,
  MONTH,
  YEAR;

  /** First day of the bucket containing {@code d}. */
  public LocalDate start(LocalDate d) {
    return switch (this) {
      case DAY -> d;
      case WEEK -> d.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
      case MONTH -> d.withDayOfMonth(1);
      case YEAR -> d.withDayOfYear(1);
    };
  }

  /** First day of the next bucket. */
  public LocalDate next(LocalDate bucketStart) {
    return switch (this) {
      case DAY -> bucketStart.plusDays(1);
      case WEEK -> bucketStart.plusWeeks(1);
      case MONTH -> bucketStart.plusMonths(1);
      case YEAR -> bucketStart.plusYears(1);
    };
  }

  /** The unit for PostgreSQL's {@code date_trunc}. */
  public String sqlUnit() {
    return name().toLowerCase(java.util.Locale.ROOT);
  }
}
