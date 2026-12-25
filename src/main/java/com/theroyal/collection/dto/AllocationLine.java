package com.theroyal.collection.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Money a payment put on one installment. {@code kind} is relative to the payment date: ARREARS
 * (due before), DUE_TODAY, ADVANCE (due later).
 */
public record AllocationLine(
    int seq, int versionNo, LocalDate dueDate, BigDecimal amount, String kind, boolean settles) {}
