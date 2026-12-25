package com.theroyal.loan.calculation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.stream.Collectors;

/** Builds the computed collection calendar of a loan (spec §7). Nothing here is stored. */
public final class CalendarBuilder {

  /**
   * @param payments net cash per payment date (reversed payments excluded)
   * @param reductions interest waived + principal written off (applied to every row)
   */
  public record Input(
      List<InstallmentSnapshot> installments,
      Map<LocalDate, BigDecimal> payments,
      CollectionCalendar calendar,
      BigDecimal totalPayable,
      BigDecimal reductions,
      BigDecimal installmentAmount,
      LocalDate firstDueDate,
      LocalDate expectedEndDate,
      LocalDate projectedCompletionDate,
      int graceDays,
      boolean includeSuperseded) {}

  private CalendarBuilder() {}

  public static List<CalendarRow> build(Input in, LocalDate asOf, LocalDate from, LocalDate to) {
    TreeMap<LocalDate, BigDecimal> paid = new TreeMap<>(in.payments());
    List<CalendarRow> rows = new ArrayList<>();
    Set<LocalDate> installmentDates =
        in.installments().stream()
            .filter(i -> !i.superseded())
            .map(InstallmentSnapshot::dueDate)
            .collect(Collectors.toSet());

    for (InstallmentSnapshot i : in.installments()) {
      if ((i.superseded() && !in.includeSuperseded()) || outside(i.dueDate(), from, to)) {
        continue;
      }
      InstallmentStatusRules.Evaluation e =
          InstallmentStatusRules.evaluate(i, asOf, in.graceDays());
      rows.add(
          new CalendarRow(
              i.dueDate(),
              CalendarRow.Kind.INSTALLMENT,
              i.seq(),
              i.expected(),
              received(paid, i.dueDate()),
              e.status(),
              e.advance(),
              e.clearedOn(),
              i.remaining(),
              running(in, paid, i.dueDate())));
    }

    LocalDate lastDay = later(in.expectedEndDate(), in.projectedCompletionDate());
    for (LocalDate h : in.calendar().holidays()) {
      if (!h.isBefore(in.firstDueDate()) && !h.isAfter(lastDay) && !outside(h, from, to)) {
        rows.add(row(h, CalendarRow.Kind.HOLIDAY, null, paid, in));
      }
    }

    LocalDate extensionEnd = later(asOf, in.projectedCompletionDate());
    BigDecimal outstandingNow = running(in, paid, asOf);
    if (outstandingNow.signum() > 0 || extensionEnd.isAfter(in.expectedEndDate())) {
      for (LocalDate d = in.expectedEndDate().plusDays(1);
          !d.isAfter(extensionEnd);
          d = d.plusDays(1)) {
        boolean owedThen = running(in, paid, d.minusDays(1)).signum() > 0;
        if (owedThen
            && in.calendar().isCollectionDay(d)
            && !installmentDates.contains(d)
            && !outside(d, from, to)) {
          BigDecimal expected = d.isBefore(asOf) ? null : in.installmentAmount();
          rows.add(row(d, CalendarRow.Kind.EXTENSION, expected, paid, in));
        }
      }
    }

    Set<LocalDate> covered = rows.stream().map(CalendarRow::date).collect(Collectors.toSet());
    for (Map.Entry<LocalDate, BigDecimal> p : paid.entrySet()) {
      if (!covered.contains(p.getKey()) && !outside(p.getKey(), from, to)) {
        rows.add(row(p.getKey(), CalendarRow.Kind.PAYMENT_ONLY, null, paid, in));
      }
    }
    rows.sort(
        Comparator.comparing(CalendarRow::date).thenComparing(r -> r.seq() == null ? 0 : r.seq()));
    return rows;
  }

  private static CalendarRow row(
      LocalDate d,
      CalendarRow.Kind kind,
      BigDecimal expected,
      TreeMap<LocalDate, BigDecimal> paid,
      Input in) {
    return new CalendarRow(
        d, kind, null, expected, received(paid, d), null, false, null, null, running(in, paid, d));
  }

  private static BigDecimal received(TreeMap<LocalDate, BigDecimal> paid, LocalDate d) {
    return paid.getOrDefault(d, BigDecimal.ZERO.setScale(2));
  }

  private static BigDecimal running(Input in, TreeMap<LocalDate, BigDecimal> paid, LocalDate d) {
    BigDecimal collected =
        paid.headMap(d, true).values().stream().reduce(Amounts.ZERO, BigDecimal::add);
    return in.totalPayable().subtract(collected).subtract(in.reductions()).max(Amounts.ZERO);
  }

  private static boolean outside(LocalDate d, LocalDate from, LocalDate to) {
    return (from != null && d.isBefore(from)) || (to != null && d.isAfter(to));
  }

  private static LocalDate later(LocalDate a, LocalDate b) {
    return b == null || a.isAfter(b) ? a : b;
  }
}
