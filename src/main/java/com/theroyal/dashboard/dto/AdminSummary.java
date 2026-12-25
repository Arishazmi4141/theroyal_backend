package com.theroyal.dashboard.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * The admin dashboard (A-01) and financial overview (A-23), with the metric definitions of spec
 * §15. Amounts are strings in JSON. {@code loanType} (null = all) filters every loan-based figure;
 * {@link Business} and expenses are always business-wide, because they belong to no loan type.
 *
 * @param asOf today (IST): {@link Today}, {@link Position}, {@link Business} and {@link Estimate}
 *     are as of now; {@link Period} covers {@code from}..{@code to}
 */
public record AdminSummary(
    LocalDate asOf,
    Instant generatedAt,
    LocalDate from,
    LocalDate to,
    String loanType,
    Today today,
    Position position,
    Business business,
    Period period,
    Estimate estimate,
    List<OverdueLoan> topOverdue,
    ActionItems actionItems) {

  /**
   * Today, whatever the period.
   *
   * @param due amount scheduled for today on ACTIVE loans (installments due today)
   * @param collected cash received today (collections − reversals posted today)
   * @param collectedPercent collected ÷ due × 100 (can exceed 100 when arrears are paid); null when
   *     nothing is due
   * @param remaining still unpaid on installments due today or earlier (today + arrears)
   * @param overdue unpaid beyond the grace days
   * @param loansDue ACTIVE loans with an installment due today
   * @param receipts receipts dated today (renewal settlements excluded)
   */
  public record Today(
      BigDecimal due,
      BigDecimal collected,
      BigDecimal collectedPercent,
      BigDecimal remaining,
      BigDecimal overdue,
      int loansDue,
      int receipts) {}

  /**
   * Loan book as of now.
   *
   * @param principalOutstanding principal still owed (balance of 1200 for the selected loans)
   * @param expectedReceivables total outstanding on ACTIVE loans (principal + contract interest)
   * @param contractInterestOutstanding memo: contract interest not yet recognised or waived
   * @param arrears unpaid on installments due before today
   * @param overdueAmount the part of the arrears beyond the grace days
   * @param inArrearsLoans ACTIVE loans IN_ARREARS (computed live, spec §6.4)
   * @param pastMaturityLoans ACTIVE loans PAST_MATURITY
   * @param activeCustomers customers with at least one ACTIVE loan
   * @param closedLoans CLOSED loans; {@code renewedLoans} closed by renewal
   */
  public record Position(
      BigDecimal principalOutstanding,
      BigDecimal expectedReceivables,
      BigDecimal contractInterestOutstanding,
      BigDecimal arrears,
      BigDecimal overdueAmount,
      int activeLoans,
      int inArrearsLoans,
      int pastMaturityLoans,
      int activeCustomers,
      int closedLoans,
      int renewedLoans) {}

  /**
   * Business-wide, never filtered by loan type.
   *
   * @param capitalInvested owner capital − drawings (3000 − 3100)
   * @param cashInBusiness 1000; {@code bank} 1100; {@code cashWithEmployees} Σ 1010-x
   */
  public record Business(
      BigDecimal capitalInvested,
      BigDecimal cashInBusiness,
      BigDecimal bank,
      BigDecimal cashWithEmployees,
      int activeEmployees,
      int activeCustomerRecords) {}

  /**
   * Flows from {@code from} to {@code to} (by business date; reversals net in the period they are
   * posted). Cash received = principal recovered + interest earned (cash).
   *
   * @param moneyDisbursed cash out on disbursements, top-ups and renewals (net cash only)
   * @param grossNewLending principal lent, including amounts carried forward by renewals
   * @param interestViaRenewal interest realised by carry-forward renewals (non-cash)
   * @param expenses business-wide, even when a loan type is selected
   * @param contribution interest (cash + renewal) + recoveries − write-offs, for the selection
   * @param realizedProfit contribution − expenses; null when a loan type is selected (expenses
   *     belong to no loan type)
   * @param dueInPeriod amount scheduled in the period (a superseded installment counts at what was
   *     paid on it)
   * @param collectedOnDue part of it paid by the end of the period
   * @param collectionEfficiency collectedOnDue ÷ dueInPeriod × 100; null when nothing was due
   */
  public record Period(
      BigDecimal moneyDisbursed,
      BigDecimal grossNewLending,
      BigDecimal cashReceived,
      BigDecimal principalRecovered,
      BigDecimal interestEarned,
      BigDecimal interestViaRenewal,
      BigDecimal recoveries,
      BigDecimal writeOffs,
      BigDecimal expenses,
      BigDecimal contribution,
      BigDecimal realizedProfit,
      BigDecimal dueInPeriod,
      BigDecimal collectedOnDue,
      BigDecimal collectionEfficiency) {}

  /**
   * Profit to date and the estimate (spec §15).
   *
   * @param realizedProfitToDate all-time realised profit; null when a loan type is selected
   * @param contractInterestCurrent contract interest outstanding on ACTIVE loans that are CURRENT
   * @param estimatedProfit realised to date + contractInterestCurrent (an estimate); null when a
   *     loan type is selected
   * @param atRiskInterest contract interest outstanding on loans IN_ARREARS or PAST_MATURITY
   */
  public record Estimate(
      BigDecimal realizedProfitToDate,
      BigDecimal contributionToDate,
      BigDecimal contractInterestCurrent,
      BigDecimal estimatedProfit,
      BigDecimal atRiskInterest,
      int atRiskLoans) {}

  /** One of the ten loans with the largest overdue amount. */
  public record OverdueLoan(
      String loanNumber,
      String loanType,
      String customerName,
      String collectorName,
      BigDecimal arrears,
      BigDecimal overdue,
      int daysPastDue,
      String delinquency) {}

  /**
   * Things waiting for the admin.
   *
   * @param lastNightlyRun business date of the latest finished nightly run (null if none)
   * @param nightlyUpToDate a run for today finished (SUCCEEDED or PARTIAL)
   */
  public record ActionItems(
      int pendingTopups,
      int pendingReversalRequests,
      int readyToClose,
      LocalDate lastNightlyRun,
      String lastNightlyStatus,
      Integer lastMismatchCount,
      boolean nightlyUpToDate) {}
}
