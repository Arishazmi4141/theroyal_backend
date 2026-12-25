package com.theroyal.loan.calculation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * An installment with the live (not reversed) allocations it received, as input to the status
 * rules, balances and calendar.
 */
public record InstallmentSnapshot(
    long id,
    int versionNo,
    int seq,
    LocalDate dueDate,
    BigDecimal expected,
    List<Part> allocations,
    boolean superseded,
    String adjustmentReason) {

  /** Money from one payment, by its payment date. */
  public record Part(LocalDate paymentDate, BigDecimal amount) {}

  public InstallmentSnapshot {
    allocations = List.copyOf(allocations);
  }

  /** A copy with one more part (a payment being previewed). */
  public InstallmentSnapshot withPart(Part part) {
    List<Part> more = new java.util.ArrayList<>(allocations);
    more.add(part);
    return new InstallmentSnapshot(
        id, versionNo, seq, dueDate, expected, more, superseded, adjustmentReason);
  }

  /** A copy without the parts paid on {@code day} (the position at the start of that day). */
  public InstallmentSnapshot withoutPartsOn(LocalDate day) {
    return new InstallmentSnapshot(
        id,
        versionNo,
        seq,
        dueDate,
        expected,
        allocations.stream().filter(p -> !p.paymentDate().equals(day)).toList(),
        superseded,
        adjustmentReason);
  }

  public BigDecimal allocated() {
    return allocations.stream().map(Part::amount).reduce(Amounts.ZERO, BigDecimal::add);
  }

  public BigDecimal remaining() {
    return expected.subtract(allocated());
  }

  /** Allocations from payments made on or before the due date (spec §7.1 {@code onTime}). */
  public BigDecimal onTime() {
    return allocations.stream()
        .filter(p -> !p.paymentDate().isAfter(dueDate))
        .map(Part::amount)
        .reduce(Amounts.ZERO, BigDecimal::add);
  }

  /** The date it became fully paid, or null. */
  public LocalDate clearedOn() {
    if (allocations.isEmpty() || remaining().signum() > 0) {
      return null;
    }
    return allocations.stream().map(Part::paymentDate).max(LocalDate::compareTo).orElse(null);
  }
}
