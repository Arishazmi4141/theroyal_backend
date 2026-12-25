package com.theroyal.dashboard.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * A time series for the dashboard charts. Every bucket of the range is present (zero when nothing
 * happened), so charts never skip a day.
 *
 * @param series names of the values in each bucket, in display order
 */
public record ChartResponse(
    String chart,
    String granularity,
    LocalDate from,
    LocalDate to,
    String loanType,
    List<String> series,
    List<Bucket> buckets) {

  /**
   * @param start first day of the bucket inside the range; {@code end} its last day
   * @param count receipts in the bucket (collections chart only, else null)
   */
  public record Bucket(
      LocalDate start, LocalDate end, Map<String, BigDecimal> values, Long count) {}
}
