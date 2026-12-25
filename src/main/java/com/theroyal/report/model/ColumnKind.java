package com.theroyal.report.model;

/**
 * How a cell is typed, sorted and rendered. Cell values: TEXT {@code String}, MONEY and PERCENT
 * {@code BigDecimal}, COUNT {@code Integer}/{@code Long}, DATE {@code LocalDate}, DATE_TIME {@code
 * OffsetDateTime} (IST).
 */
public enum ColumnKind {
  TEXT,
  MONEY,
  COUNT,
  PERCENT,
  DATE,
  DATE_TIME
}
