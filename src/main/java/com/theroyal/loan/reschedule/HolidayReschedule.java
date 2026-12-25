package com.theroyal.loan.reschedule;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The loans a holiday falls on (A-29 "N active loans have installments on this date"): for each,
 * the installments that move, or why it cannot be moved. After the reschedule the same shape lists
 * what was applied.
 *
 * @param ready loans that can be (or were) moved
 * @param conflicts loans left as they are
 */
public record HolidayReschedule(
    UUID holidayId, LocalDate date, String name, int ready, int conflicts, List<LoanShift> loans) {

  /**
   * @param status READY (preview), APPLIED (done) or CONFLICT
   * @param conflict NEXT_DUE_CONFLICT or PENDING_REVERSAL_REQUEST
   */
  public record LoanShift(
      String loanNumber,
      String loanType,
      String customerRef,
      String customerName,
      String status,
      String conflict,
      String message,
      Integer scheduleVersion,
      BigDecimal movedTotal,
      LocalDate currentExpectedEndDate,
      LocalDate newExpectedEndDate,
      List<Move> moves) {}

  public record Move(int seq, LocalDate oldDate, LocalDate newDate, BigDecimal amount) {}
}
