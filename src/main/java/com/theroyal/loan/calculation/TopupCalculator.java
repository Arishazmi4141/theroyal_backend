package com.theroyal.loan.calculation;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * The new schedule segment of a top-up (spec §8, Q-9 combined schedule, TV-16). Every installment
 * of the current schedule due after the effective date {@code E} is superseded (its allocations
 * stay; it counts at what was paid towards it). Their unpaid amount, the top-up and its interest
 * become one segment of regular installments starting on the first collection day after {@code E}.
 * Arrears (due on or before {@code E}) are untouched and collected first.
 */
public final class TopupCalculator {

  /** A schedule longer than this is refused (a lower installment amount than sensible). */
  public static final int MAX_SEGMENT_INSTALLMENTS = 3660;

  /** The code of the error raised when no money would move into the new segment. */
  public static final String NOTHING_TO_RESCHEDULE = "NOTHING_TO_RESCHEDULE";

  /**
   * @param amount the top-up principal {@code TU}
   * @param interest the top-up interest {@code TU_I}
   * @param installmentAmount the new regular installment {@code a'}
   * @param effectiveDate {@code E}
   */
  public record Terms(
      BigDecimal amount,
      BigDecimal interest,
      BigDecimal installmentAmount,
      LocalDate effectiveDate) {}

  /** Where the new segment's dates come from. */
  public record Calendar(
      LoanType loanType,
      LocalDate firstDueDate,
      Set<DayOfWeek> collectionDays,
      Set<LocalDate> holidays) {}

  /**
   * @param supersededIds installments replaced by the segment
   * @param futureUnpaid what was still open on them
   * @param keptCount installments of the current schedule that stay live
   * @param foldedCount arrears folded into the segment (reschedule only, spec §9)
   * @param foldedUnpaid what was still open on them
   */
  public record Segment(
      List<Long> supersededIds,
      BigDecimal futureUnpaid,
      int foldedCount,
      BigDecimal foldedUnpaid,
      BigDecimal segmentTotal,
      BigDecimal installmentAmount,
      BigDecimal lastInstallmentAmount,
      int keptCount,
      List<Schedule.Line> lines) {

    public int count() {
      return lines.size();
    }

    public LocalDate firstDueDate() {
      return lines.get(0).dueDate();
    }

    public LocalDate expectedEndDate() {
      return lines.get(lines.size() - 1).dueDate();
    }
  }

  private TopupCalculator() {}

  /**
   * @param installments the loan's installments, payable amounts net of waivers
   */
  public static Segment calculate(List<InstallmentSnapshot> installments, Terms t, Calendar cal) {
    BigDecimal amount = Amounts.positiveMoney(t.amount(), "amount");
    BigDecimal interest = Amounts.money(t.interest(), "interestAmount");
    return build(
        installments, amount.add(interest), t.installmentAmount(), t.effectiveDate(), null, cal);
  }

  /**
   * The segment that replaces every installment due after {@code e} and, when {@code foldBefore} is
   * given, every installment due before it that is still open (folded arrears), with {@code extra}
   * added to what was still open on them.
   */
  static Segment build(
      List<InstallmentSnapshot> installments,
      BigDecimal extra,
      BigDecimal installmentAmount,
      LocalDate e,
      LocalDate foldBefore,
      Calendar cal) {
    BigDecimal a = Amounts.positiveMoney(installmentAmount, "installmentAmount");
    List<Long> superseded = new ArrayList<>();
    BigDecimal futureUnpaid = Amounts.ZERO;
    BigDecimal foldedUnpaid = Amounts.ZERO;
    int folded = 0;
    int kept = 0;
    int maxKeptSeq = 0;
    for (InstallmentSnapshot i : installments) {
      if (i.superseded()) {
        continue;
      }
      if (i.dueDate().isAfter(e)) {
        superseded.add(i.id());
        futureUnpaid = futureUnpaid.add(i.remaining());
      } else if (foldBefore != null
          && i.dueDate().isBefore(foldBefore)
          && i.remaining().signum() > 0) {
        superseded.add(i.id());
        foldedUnpaid = foldedUnpaid.add(i.remaining());
        folded++;
      } else {
        kept++;
        maxKeptSeq = Math.max(maxKeptSeq, i.seq());
      }
    }
    BigDecimal moved = futureUnpaid.add(foldedUnpaid).add(extra);
    if (moved.signum() == 0) {
      throw new IllegalTermsException(
          "effectiveDate",
          NOTHING_TO_RESCHEDULE,
          "nothing is left to pay on the installments moved");
    }
    BigDecimal total = Amounts.withinRange(moved, "amount");
    long n = total.divide(a, 0, RoundingMode.CEILING).longValueExact();
    if (n > MAX_SEGMENT_INSTALLMENTS) {
      throw new IllegalTermsException(
          "installmentAmount",
          "SCHEDULE_TOO_LONG",
          "gives " + n + " installments; use a larger installment amount");
    }
    int count = (int) n;
    BigDecimal last = total.subtract(a.multiply(BigDecimal.valueOf(count - 1L)));

    List<LocalDate> dates = dates(cal, e, count);
    List<Schedule.Line> lines = new ArrayList<>(count);
    for (int k = 0; k < count; k++) {
      lines.add(new Schedule.Line(maxKeptSeq + k + 1, dates.get(k), k == count - 1 ? last : a));
    }
    return new Segment(superseded, futureUnpaid, folded, foldedUnpaid, total, a, last, kept, lines);
  }

  /** Due dates from the first collection day after {@code e}. */
  static List<LocalDate> dates(Calendar cal, LocalDate e, int count) {
    try {
      return switch (cal.loanType()) {
        case DAILY ->
            ScheduleDates.daily(e.plusDays(1), count, cal.collectionDays(), cal.holidays());
        case WEEKLY ->
            ScheduleDates.weekly(nextWeeklyAnchor(cal.firstDueDate(), e), count, cal.holidays());
        case MONTHLY ->
            throw new IllegalTermsException(
                "loanType", "TOPUP_NOT_SUPPORTED", "monthly loans are renewed, not topped up");
      };
    } catch (IllegalTermsException ex) {
      if (ex.field().equals("installmentCount")) {
        throw new IllegalTermsException("installmentAmount", ex.code(), ex.getMessage());
      }
      throw ex;
    }
  }

  /** The first weekly anchor ({@code firstDue + 7k}) after {@code e}; holidays shift it later. */
  static LocalDate nextWeeklyAnchor(LocalDate firstDue, LocalDate e) {
    if (firstDue.isAfter(e)) {
      return firstDue;
    }
    long weeks = ChronoUnit.DAYS.between(firstDue, e) / 7 + 1;
    return firstDue.plusWeeks(weeks);
  }
}
