package com.theroyal.loan.calculation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

/**
 * A generated schedule: pricing plus one due date per installment. {@link #expectedEndDate()} is
 * the contract end date; it changes only with a new schedule version (D-14).
 */
public record Schedule(Pricing pricing, List<Line> lines) {

  /** One installment (1-based {@code seq}). */
  public record Line(int seq, LocalDate dueDate, BigDecimal amount) {}

  public Schedule {
    lines = List.copyOf(lines);
  }

  /** Pairs pricing with due dates; both must have the same number of installments. */
  public static Schedule of(Pricing pricing, List<LocalDate> dueDates) {
    if (dueDates.size() != pricing.installmentCount()) {
      throw new IllegalArgumentException(
          "dates ("
              + dueDates.size()
              + ") and amounts ("
              + pricing.installmentCount()
              + ") differ");
    }
    List<Line> lines = new ArrayList<>(dueDates.size());
    for (int i = 0; i < dueDates.size(); i++) {
      lines.add(new Line(i + 1, dueDates.get(i), pricing.installmentAmounts().get(i)));
    }
    return new Schedule(pricing, lines);
  }

  public LocalDate firstDueDate() {
    return lines.get(0).dueDate();
  }

  public LocalDate expectedEndDate() {
    return lines.get(lines.size() - 1).dueDate();
  }
}
