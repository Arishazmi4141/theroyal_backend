package com.theroyal.loan.calculation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.List;
import java.util.Objects;

/** Outstanding, arrears, DPD, delinquency and projected completion (spec §6, OD-2). */
public final class LoanPositionCalculator {

  /**
   * Everything the formulas need. {@code principal} is {@code P} (original + top-ups), {@code
   * collected} is net {@code C}; {@code paymentDates} are dates of live payments.
   */
  public record Input(
      LoanType loanType,
      BigDecimal principal,
      BigDecimal totalPayable,
      BigDecimal collected,
      BigDecimal interestWaived,
      BigDecimal principalWrittenOff,
      BigDecimal installmentAmount,
      LocalDate firstDueDate,
      LocalDate expectedEndDate,
      int graceDays,
      CollectionCalendar calendar,
      List<InstallmentSnapshot> installments,
      Collection<LocalDate> paymentDates) {}

  private LoanPositionCalculator() {}

  public static LoanPosition calculate(Input in, LocalDate asOf) {
    BigDecimal outstanding =
        in.totalPayable()
            .subtract(in.collected())
            .subtract(in.interestWaived())
            .subtract(in.principalWrittenOff());
    BigDecimal principalRecovered =
        PrincipalFirst.principalRecovered(in.collected(), in.principal());
    BigDecimal interestRecognized =
        PrincipalFirst.interestRecognized(in.collected(), in.principal());
    BigDecimal interest = in.totalPayable().subtract(in.principal());

    BigDecimal dueToday = BigDecimal.ZERO.setScale(2);
    BigDecimal arrears = BigDecimal.ZERO.setScale(2);
    LocalDate oldestUnpaid = null;
    int missed = 0;
    boolean beyondGrace = false;
    // Nothing left to pay (fully paid, waived or written off): unpaid rows are history, not dues.
    List<InstallmentSnapshot> open = outstanding.signum() > 0 ? in.installments() : List.of();
    for (InstallmentSnapshot i : open) {
      if (i.superseded() || i.remaining().signum() <= 0) {
        continue;
      }
      if (!i.dueDate().isAfter(asOf)) {
        dueToday = dueToday.add(i.remaining());
      }
      if (i.dueDate().isBefore(asOf)) {
        arrears = arrears.add(i.remaining());
        missed++;
        if (oldestUnpaid == null || i.dueDate().isBefore(oldestUnpaid)) {
          oldestUnpaid = i.dueDate();
        }
        if (i.dueDate().isBefore(asOf.minusDays(in.graceDays()))) {
          beyondGrace = true;
        }
      }
    }
    int dpd = oldestUnpaid == null ? 0 : (int) ChronoUnit.DAYS.between(oldestUnpaid, asOf);
    DelinquencyState state;
    if (asOf.isAfter(in.expectedEndDate()) && outstanding.signum() > 0) {
      state = DelinquencyState.PAST_MATURITY;
    } else if (beyondGrace) {
      state = DelinquencyState.IN_ARREARS;
    } else {
      state = DelinquencyState.CURRENT;
    }
    return new LoanPosition(
        asOf,
        outstanding,
        in.principal().subtract(principalRecovered).subtract(in.principalWrittenOff()),
        interest.subtract(interestRecognized).subtract(in.interestWaived()),
        principalRecovered,
        interestRecognized,
        dueToday,
        arrears,
        dpd,
        missed,
        state,
        projectedCompletion(in, asOf, outstanding));
  }

  /**
   * A cancelled loan (OD-7): it never owed anything, so every figure is zero and its contract end
   * date stands.
   */
  public static LoanPosition cancelled(LocalDate asOf, LocalDate expectedEndDate) {
    BigDecimal zero = BigDecimal.ZERO.setScale(2);
    return new LoanPosition(
        asOf,
        zero,
        zero,
        zero,
        zero,
        zero,
        zero,
        zero,
        0,
        0,
        DelinquencyState.CURRENT,
        expectedEndDate);
  }

  /**
   * Spec §6.5: the date the loan is repaid if the regular installment is paid on every collection
   * day from now on. Fully paid: the date of the last settling payment.
   */
  static LocalDate projectedCompletion(Input in, LocalDate asOf, BigDecimal outstanding) {
    if (outstanding.signum() <= 0) {
      return in.paymentDates().stream()
          .filter(Objects::nonNull)
          .max(LocalDate::compareTo)
          .orElse(in.expectedEndDate());
    }
    if (in.loanType() == LoanType.MONTHLY) {
      LocalDate lastUnpaid =
          in.installments().stream()
              .filter(i -> !i.superseded() && i.remaining().signum() > 0)
              .map(InstallmentSnapshot::dueDate)
              .max(LocalDate::compareTo)
              .orElse(asOf);
      return lastUnpaid.isBefore(asOf) ? asOf : lastUnpaid;
    }
    boolean dueTodayOpen =
        in.installments().stream()
            .anyMatch(
                i -> !i.superseded() && i.dueDate().equals(asOf) && i.remaining().signum() > 0);
    boolean pastMaturityNoPaymentToday =
        asOf.isAfter(in.expectedEndDate()) && !in.paymentDates().contains(asOf);
    LocalDate start =
        dueTodayOpen || pastMaturityNoPaymentToday ? asOf : in.calendar().nextAfter(asOf);
    if (start.isBefore(in.firstDueDate())) {
      start = in.firstDueDate();
    }
    long k = outstanding.divide(in.installmentAmount(), 0, RoundingMode.CEILING).longValueExact();
    return in.calendar().nthFrom(start, k);
  }
}
