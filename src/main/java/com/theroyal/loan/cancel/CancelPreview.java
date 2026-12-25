package com.theroyal.loan.cancel;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * What cancelling the loan would do (A-10 confirmation dialog): whether it is allowed, what stands
 * in the way, and the reversal journal it would post.
 *
 * @param blockers empty when {@code cancellable}; each names one thing that has happened on the
 *     loan
 * @param reversalLines the disbursement journal's lines with debit and credit swapped
 * @param openTopupRequests undecided top-up requests that the cancellation cancels too
 */
public record CancelPreview(
    String loanNumber,
    String loanType,
    String status,
    boolean cancellable,
    List<Blocker> blockers,
    BigDecimal principal,
    LocalDate disbursementDate,
    String disbursementJournalNo,
    LocalDate reversalDate,
    List<Line> reversalLines,
    int openTopupRequests,
    String summary) {

  public record Blocker(String code, String message) {}

  public record Line(String accountCode, String accountName, BigDecimal debit, BigDecimal credit) {}
}
