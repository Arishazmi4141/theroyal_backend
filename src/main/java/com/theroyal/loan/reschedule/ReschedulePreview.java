package com.theroyal.loan.reschedule;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * What a reschedule would do (spec §9): the installments it replaces, the new segment and the loan
 * before and after. {@code totalOutstanding} never changes.
 */
public record ReschedulePreview(
    String loanNumber,
    String loanType,
    LocalDate effectiveDate,
    boolean foldArrears,
    BigDecimal totalOutstanding,
    BigDecimal arrears,
    BigDecimal currentInstallmentAmount,
    LocalDate currentExpectedEndDate,
    BigDecimal futureUnpaid,
    int foldedInstallments,
    BigDecimal foldedUnpaid,
    int supersededInstallments,
    BigDecimal segmentTotal,
    BigDecimal installmentAmount,
    BigDecimal lastInstallmentAmount,
    int segmentInstallments,
    LocalDate firstDueDate,
    LocalDate newExpectedEndDate,
    int installmentCountAfter,
    List<Warning> warnings,
    List<Line> schedulePreview) {

  public record Warning(String code, String message) {}

  public record Line(int seq, LocalDate dueDate, BigDecimal amount) {}
}
