package com.theroyal.loan.calculation;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One calendar row (spec §7).
 *
 * @param expected null for holidays, payment-only days and past extension days
 * @param status null for non-installment rows
 * @param remaining what is still due on this installment (installment rows only)
 * @param runningOutstanding {@code T − C} at the end of that date
 */
public record CalendarRow(
    LocalDate date,
    Kind kind,
    Integer seq,
    BigDecimal expected,
    BigDecimal receivedThatDay,
    InstallmentStatus status,
    boolean advance,
    LocalDate clearedOn,
    BigDecimal remaining,
    BigDecimal runningOutstanding) {

  public enum Kind {
    /** A scheduled installment. */
    INSTALLMENT,
    /** An admin-defined holiday inside the loan's span. */
    HOLIDAY,
    /** A collection day after the contract end date while money is still owed (OD-2). */
    EXTENSION,
    /** Money received on a day that has no other row (e.g. before the first due date). */
    PAYMENT_ONLY
  }
}
