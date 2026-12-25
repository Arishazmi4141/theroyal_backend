package com.theroyal.customer.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A customer's totals (A-04 KPI strip and Loans tab header). Lifetime money figures come from the
 * ledger lines of the customer's loans (same definitions as the dashboard, D-100); the position is
 * live from installments (D-92). Only loan types the caller views in full are included ({@code
 * loanTypes}).
 *
 * @param principalLent principal lent incl. top-ups and renewal principal, less cancelled loans
 * @param moneyDisbursed cash handed over (a carry-forward renewal hands over only its net cash)
 * @param cashCollected cash received from collections, net of reversals (renewal settlements are
 *     not cash)
 * @param principalOutstanding principal still owed (ledger 1200)
 * @param outstanding total still owed on ACTIVE loans (principal + contract interest)
 * @param overdue unpaid beyond each loan's grace days
 */
public record CustomerSummary(
    UUID customerId,
    String customerRef,
    String name,
    String status,
    List<String> loanTypes,
    Loans loans,
    BigDecimal principalLent,
    BigDecimal moneyDisbursed,
    BigDecimal cashCollected,
    BigDecimal principalRecovered,
    BigDecimal interestEarned,
    BigDecimal interestViaRenewal,
    BigDecimal recoveriesAfterWriteOff,
    BigDecimal principalWrittenOff,
    BigDecimal outstanding,
    BigDecimal principalOutstanding,
    BigDecimal arrears,
    BigDecimal overdue,
    BigDecimal dueToday,
    Missed missed,
    LocalDate lastPaymentDate) {

  /** Loans by status; {@code inArrears} and {@code pastMaturity} are among the active ones. */
  public record Loans(
      int total,
      int active,
      int inArrears,
      int pastMaturity,
      int closed,
      int renewed,
      int writtenOff,
      int cancelled) {}

  /**
   * Installments not paid in full by their due date (the Missed payments tab).
   *
   * @param ever all of them, cleared or not
   * @param open those still owed now
   * @param openAmount what is still owed on them
   */
  public record Missed(int ever, int open, BigDecimal openAmount) {}
}
