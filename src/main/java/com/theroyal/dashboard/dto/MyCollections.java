package com.theroyal.dashboard.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * The caller's own collections for a day, week, month or year (E-01 summaries, E-09..E-12).
 * Receipts the caller recorded, net of reversals posted in the period.
 *
 * @param byMethod CASH, UPI, BANK_TRANSFER, OTHER
 * @param target due in the period on the daily loans assigned to the caller on each due date (null
 *     for a user who is not an employee)
 * @param efficiency collected ÷ target × 100 (null when the target is zero or unknown)
 */
public record MyCollections(
    String granularity,
    LocalDate from,
    LocalDate to,
    BigDecimal collected,
    int receipts,
    Map<String, BigDecimal> byMethod,
    BigDecimal target,
    BigDecimal efficiency,
    List<Bucket> buckets) {

  public record Bucket(LocalDate start, LocalDate end, BigDecimal collected, int receipts) {}
}
