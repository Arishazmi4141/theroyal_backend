package com.theroyal.expense.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Posted (not reversed) expenses of a period, by category, with the period of the same length just
 * before it (A-22 KPI strip and donut).
 */
public record ExpenseSummary(
    LocalDate from,
    LocalDate to,
    BigDecimal total,
    long count,
    List<ByCategory> byCategory,
    LocalDate previousFrom,
    LocalDate previousTo,
    BigDecimal previousTotal) {

  public record ByCategory(UUID categoryId, String name, BigDecimal total, long count) {}
}
