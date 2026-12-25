package com.theroyal.loan.calculation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * A reschedule (spec §9): a top-up with nothing added. Every installment due after the effective
 * date {@code E} is superseded and what was still open on it becomes a segment of regular
 * installments from the first collection day after {@code E}. With {@code foldArrears}, the
 * installments due before {@code today} that are still open are superseded too and their unpaid
 * amount moves into the segment. What the loan owes never changes.
 */
public final class RescheduleCalculator {

  private RescheduleCalculator() {}

  /**
   * @param installments the loan's installments, payable amounts net of waivers
   * @throws IllegalTermsException with code {@link TopupCalculator#NOTHING_TO_RESCHEDULE} when no
   *     open amount would move
   */
  public static TopupCalculator.Segment calculate(
      List<InstallmentSnapshot> installments,
      BigDecimal installmentAmount,
      LocalDate effectiveDate,
      LocalDate today,
      boolean foldArrears,
      TopupCalculator.Calendar cal) {
    if (cal.loanType() == LoanType.MONTHLY) {
      throw new IllegalTermsException(
          "loanType", "RESCHEDULE_NOT_SUPPORTED", "monthly loans are renewed or settled instead");
    }
    return TopupCalculator.build(
        installments,
        Amounts.ZERO,
        installmentAmount,
        effectiveDate,
        foldArrears ? today : null,
        cal);
  }
}
