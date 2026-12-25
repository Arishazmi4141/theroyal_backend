package com.theroyal.loan.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * Balances at {@code asOf} (spec §6), shared by admin and collector views.
 *
 * @param projectedDaysVsContract days the projected completion is after (+) or before (−) the
 *     contract end date
 */
public record LoanBalances(
    LocalDate asOf,
    BigDecimal totalCollected,
    BigDecimal totalOutstanding,
    BigDecimal dueToday,
    BigDecimal arrears,
    int daysPastDue,
    int missedInstallments,
    String delinquencyState,
    LocalDate projectedCompletionDate,
    long projectedDaysVsContract,
    LocalDate lastPaymentDate) {}
