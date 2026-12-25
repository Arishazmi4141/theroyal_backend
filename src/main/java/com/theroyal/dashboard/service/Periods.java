package com.theroyal.dashboard.service;

import com.theroyal.common.error.ValidationFailedException;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;

/** Period defaults, validation and buckets for dashboards (pure). */
public final class Periods {

  /** Longest period a dashboard query may cover. */
  public static final int MAX_YEARS = 10;

  /** Most buckets in one chart: choose a larger granularity beyond this. */
  public static final int MAX_BUCKETS = 400;

  /** A bucket clipped to the requested range; {@code key} is its untrimmed first day. */
  public record Bucket(LocalDate key, LocalDate start, LocalDate end) {}

  private Periods() {}

  /**
   * [from, to]: {@code to} defaults to today and may not be later; {@code from} defaults to the
   * first day of {@code to}'s month.
   */
  public static LocalDate[] resolve(LocalDate from, LocalDate to, LocalDate today) {
    LocalDate end = to == null ? today : to;
    if (end.isAfter(today)) {
      throw ValidationFailedException.of("to", "must not be in the future");
    }
    LocalDate start = from == null ? end.withDayOfMonth(1) : from;
    if (start.isAfter(end)) {
      throw ValidationFailedException.of("from", "must not be after 'to'");
    }
    if (start.isBefore(end.minusYears(MAX_YEARS))) {
      throw ValidationFailedException.of(
          "from", "the period can be at most " + MAX_YEARS + " years");
    }
    return new LocalDate[] {start, end};
  }

  /**
   * The day, week (Monday–Sunday), month or year containing {@code date} (default today), cut off
   * at today: [first day, min(last day, today)].
   */
  public static LocalDate[] containing(Granularity g, LocalDate date, LocalDate today) {
    LocalDate anchor = date == null ? today : date;
    if (anchor.isAfter(today)) {
      throw ValidationFailedException.of("date", "must not be in the future");
    }
    if (anchor.isBefore(today.minusYears(MAX_YEARS))) {
      throw ValidationFailedException.of("date", "must be within the last " + MAX_YEARS + " years");
    }
    LocalDate from = g.start(anchor);
    LocalDate end = g.next(from).minusDays(1);
    return new LocalDate[] {from, end.isAfter(today) ? today : end};
  }

  /** Every bucket from {@code from} to {@code to}, clipped to the range. */
  public static List<Bucket> buckets(LocalDate from, LocalDate to, Granularity g) {
    List<Bucket> out = new ArrayList<>();
    for (LocalDate key = g.start(from); !key.isAfter(to); key = g.next(key)) {
      if (out.size() == MAX_BUCKETS) {
        throw ValidationFailedException.of(
            "granularity", "too many points for this period; choose a larger granularity");
      }
      LocalDate last = g.next(key).minusDays(1);
      out.add(new Bucket(key, key.isBefore(from) ? from : key, last.isAfter(to) ? to : last));
    }
    return out;
  }

  /** part ÷ whole × 100 with one decimal, or null when whole is zero. */
  public static BigDecimal percent(BigDecimal part, BigDecimal whole) {
    if (whole == null || whole.signum() == 0) {
      return null;
    }
    return part.multiply(BigDecimal.valueOf(100)).divide(whole, 1, RoundingMode.HALF_UP);
  }

  /** Days between two dates, for DPD. */
  public static int days(LocalDate from, LocalDate to) {
    return (int) ChronoUnit.DAYS.between(from, to);
  }
}
