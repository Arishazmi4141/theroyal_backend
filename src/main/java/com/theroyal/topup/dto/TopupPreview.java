package com.theroyal.topup.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * The backend-computed effect of a top-up (spec §8), shown before the admin approves. Nothing is
 * saved; approval recomputes everything.
 *
 * @param interestBasis PRODUCT_RATE (the product's flat rate) or LOAN_RATE (the loan's own interest
 *     ÷ principal) — the default for {@code interestAmount} when none is given
 * @param futureUnpaid what was still open on the installments due after the effective date
 * @param supersededInstallments how many installments the new segment replaces
 * @param arrears unpaid amounts due before today: they stay owed and are collected first
 */
public record TopupPreview(
    TopupResponse topup,
    Loan loan,
    BigDecimal amount,
    BigDecimal interestAmount,
    BigDecimal interestRatePercent,
    String interestBasis,
    BigDecimal installmentAmount,
    BigDecimal lastInstallmentAmount,
    LocalDate effectiveDate,
    BigDecimal futureUnpaid,
    int supersededInstallments,
    BigDecimal segmentTotal,
    int segmentInstallments,
    LocalDate segmentFirstDueDate,
    LocalDate newExpectedEndDate,
    BigDecimal arrears,
    After after,
    List<Warning> warnings,
    List<Line> schedulePreview) {

  /** The loan as it is now. */
  public record Loan(
      String loanNumber,
      String loanType,
      BigDecimal principal,
      BigDecimal totalPayable,
      BigDecimal totalOutstanding,
      BigDecimal installmentAmount,
      LocalDate expectedEndDate) {}

  /** The loan after the top-up. */
  public record After(
      BigDecimal principal,
      BigDecimal interest,
      BigDecimal totalPayable,
      BigDecimal totalOutstanding,
      BigDecimal principalOutstanding,
      int installmentCount) {}

  public record Warning(String code, String message) {}

  public record Line(int seq, LocalDate dueDate, BigDecimal amount) {}
}
