package com.theroyal.collection.dto;

import com.theroyal.loan.dto.LoanBalances;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * What a collection would do, computed by the backend for the confirmation dialog (D-28). The real
 * collection recomputes everything; this preview is never trusted.
 */
public record CollectionPreview(
    String loanNumber,
    String customerName,
    BigDecimal amount,
    LocalDate paymentDate,
    List<AllocationLine> allocations,
    Clears clears,
    LoanBalances before,
    LoanBalances after,
    boolean fullyPaidAfter,
    String summary) {

  /** Totals per kind: how many installments the money reaches and how much goes to each kind. */
  public record Clears(
      int arrearsInstallments,
      BigDecimal arrearsAmount,
      BigDecimal dueTodayAmount,
      int advanceInstallments,
      BigDecimal advanceAmount) {}
}
