package com.theroyal.loan.calculation;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Oldest-first settlement of a payment over open installments (spec §5.1, OD-2): arrears first,
 * then today, then future installments (advance).
 */
public final class FifoAllocator {

  /** An installment that is not superseded, with what is already allocated to it. */
  public record OpenInstallment(
      long installmentId, LocalDate dueDate, int seq, BigDecimal expected, BigDecimal allocated) {

    BigDecimal open() {
      return expected.subtract(allocated);
    }
  }

  /** The part of the payment that goes to one installment. */
  public record Take(long installmentId, BigDecimal amount, boolean settles) {}

  private FifoAllocator() {}

  /**
   * @throws IllegalArgumentException if {@code amount} is not positive or exceeds the open total
   *     (the caller rejects overpayments first, Q-33)
   */
  public static List<Take> allocate(List<OpenInstallment> installments, BigDecimal amount) {
    if (amount.signum() <= 0) {
      throw new IllegalArgumentException("amount must be positive");
    }
    List<OpenInstallment> ordered =
        installments.stream()
            .filter(i -> i.open().signum() > 0)
            .sorted(
                Comparator.comparing(OpenInstallment::dueDate)
                    .thenComparingInt(OpenInstallment::seq)
                    .thenComparingLong(OpenInstallment::installmentId))
            .toList();
    BigDecimal remaining = amount;
    List<Take> takes = new ArrayList<>();
    for (OpenInstallment i : ordered) {
      if (remaining.signum() == 0) {
        break;
      }
      BigDecimal take = remaining.min(i.open());
      takes.add(new Take(i.installmentId(), take, take.compareTo(i.open()) == 0));
      remaining = remaining.subtract(take);
    }
    if (remaining.signum() > 0) {
      throw new IllegalArgumentException("amount exceeds the open installments");
    }
    return takes;
  }
}
