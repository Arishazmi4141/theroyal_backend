package com.theroyal.loan.calculation;

import java.math.BigDecimal;
import java.time.LocalDate;

/** A loan's balances at an as-of date (spec §6). */
public record LoanPosition(
    LocalDate asOf,
    BigDecimal totalOutstanding,
    BigDecimal principalOutstanding,
    BigDecimal interestOutstanding,
    BigDecimal principalRecovered,
    BigDecimal interestRecognized,
    BigDecimal dueToday,
    BigDecimal arrears,
    int daysPastDue,
    int missedInstallments,
    DelinquencyState delinquency,
    LocalDate projectedCompletionDate) {}
