package com.theroyal.scheduler.dto;

import java.math.BigDecimal;

/**
 * A row that failed a reconciliation check.
 *
 * @param reference the loan, journal or account concerned (e.g. {@code DL-2026-00001 principal})
 * @param expected what the source records say
 * @param actual what the books (or cache) say
 */
public record Mismatch(String check, String reference, BigDecimal expected, BigDecimal actual) {}
