package com.theroyal.renewal.dto;

import java.math.BigDecimal;

/**
 * The backend-computed renewal (A-20 review step). Nothing is saved.
 *
 * @param carriedForward old dues settled out of the new disbursement (carry-forward mode)
 * @param netCash cash actually handed to the customer: new principal − carried amount
 * @param interestRealizedViaRenewal interest the old loan recognises through the renewal: non-cash
 *     income, shown separately in P&amp;L (spec §10)
 * @param newLoan the new loan's preview, as its type's create preview returns it
 */
public record RenewalPreview(
    String mode,
    OldLoan oldLoan,
    BigDecimal interestWaiver,
    BigDecimal carriedForward,
    BigDecimal netCash,
    BigDecimal principalRecoveredViaRenewal,
    BigDecimal interestRealizedViaRenewal,
    Object newLoan) {

  /** The loan being renewed, as of today. */
  public record OldLoan(
      String loanNumber,
      String loanType,
      String status,
      BigDecimal totalOutstanding,
      BigDecimal principalOutstanding,
      BigDecimal interestOutstanding,
      BigDecimal arrears) {}
}
