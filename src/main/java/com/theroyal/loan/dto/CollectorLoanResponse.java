package com.theroyal.loan.dto;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A collector's view of an assigned daily loan (docs/07 §2.5 E*): what to collect, without the
 * principal/interest split or admin notes.
 */
public record CollectorLoanResponse(
    String loanNumber,
    String status,
    UUID customerId,
    String customerRef,
    String customerName,
    String customerMobile,
    BigDecimal totalPayable,
    BigDecimal installmentAmount,
    BigDecimal lastInstallmentAmount,
    int installmentCount,
    List<DayOfWeek> collectionDays,
    LocalDate firstDueDate,
    LocalDate expectedEndDate,
    LoanBalances balances) {}
