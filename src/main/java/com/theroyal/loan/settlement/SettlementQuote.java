package com.theroyal.loan.settlement;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * GET /loans/{loanNumber}/settlement-quote (spec §11): what the customer owes today and, with an
 * {@code amount}, what settling for that amount would do. Nothing is saved.
 */
public record SettlementQuote(
    String loanNumber,
    String loanType,
    String status,
    LocalDate asOf,
    BigDecimal totalOutstanding,
    BigDecimal principalOutstanding,
    BigDecimal interestOutstanding,
    BigDecimal arrears,
    boolean readyToClose,
    boolean pendingReversalRequest,
    Proposal proposal) {

  /**
   * Settling for {@code amount}: its principal-first split, the interest discount that would be
   * waived, and the principal shortfall that would need a write-off (with the interest that the
   * write-off would waive).
   */
  public record Proposal(
      BigDecimal amount,
      BigDecimal principalPortion,
      BigDecimal interestPortion,
      BigDecimal discount,
      BigDecimal writeOffRequired,
      BigDecimal interestWaivedByWriteOff,
      boolean settlesInFull,
      String summary) {}
}
