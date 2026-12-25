package com.theroyal.loan.calculation;

import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** Installment status at an as-of date (spec §7.1, D-15). Missed days stay MISSED once cleared. */
public final class InstallmentStatusRules {

  /**
   * @param advance PAID entirely by payments made before the due date
   * @param clearedOn date it became fully paid (shown as "cleared on" when late)
   */
  public record Evaluation(InstallmentStatus status, boolean advance, LocalDate clearedOn) {}

  private InstallmentStatusRules() {}

  public static Evaluation evaluate(InstallmentSnapshot i, LocalDate asOf, int graceDays) {
    LocalDate cleared = i.clearedOn();
    if (i.superseded()) {
      return new Evaluation(InstallmentStatus.SUPERSEDED, false, cleared);
    }
    if (i.adjustmentReason() != null) {
      return new Evaluation(InstallmentStatus.ADJUSTED, false, cleared);
    }
    if (i.onTime().compareTo(i.expected()) >= 0) {
      boolean advance =
          i.allocations().stream().allMatch(p -> p.paymentDate().isBefore(i.dueDate()));
      return new Evaluation(InstallmentStatus.PAID, advance, cleared);
    }
    boolean anything = i.allocated().signum() > 0;
    if (!i.dueDate().isBefore(asOf)) {
      return new Evaluation(
          anything ? InstallmentStatus.PARTIAL : InstallmentStatus.PENDING, false, null);
    }
    if (i.remaining().signum() > 0) {
      if (ChronoUnit.DAYS.between(i.dueDate(), asOf) > graceDays) {
        return new Evaluation(InstallmentStatus.OVERDUE, false, null);
      }
      return new Evaluation(
          anything ? InstallmentStatus.PARTIAL : InstallmentStatus.MISSED, false, null);
    }
    // Fully paid, but late: keep the missed history (rule 7).
    return new Evaluation(
        i.onTime().signum() == 0 ? InstallmentStatus.MISSED : InstallmentStatus.PARTIAL,
        false,
        cleared);
  }
}
