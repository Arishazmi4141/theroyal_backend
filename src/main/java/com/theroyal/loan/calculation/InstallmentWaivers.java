package com.theroyal.loan.calculation;

import java.math.BigDecimal;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Spreads an interest waiver over the open installments, latest due first: a waiver forgives the
 * end of the contract, so earlier installments (and the arrears that drive delinquency) keep their
 * history (spec §10, §11).
 */
public final class InstallmentWaivers {

  private InstallmentWaivers() {}

  /**
   * @return installment id → amount waived on it, latest due first
   * @throws IllegalArgumentException if the open installments cannot absorb the amount
   */
  public static Map<Long, BigDecimal> spread(
      List<InstallmentSnapshot> installments, BigDecimal amount) {
    Map<Long, BigDecimal> out = new LinkedHashMap<>();
    BigDecimal left = amount;
    List<InstallmentSnapshot> open =
        installments.stream()
            .filter(i -> !i.superseded() && i.remaining().signum() > 0)
            .sorted(
                Comparator.comparing(InstallmentSnapshot::dueDate)
                    .thenComparing(InstallmentSnapshot::seq)
                    .reversed())
            .toList();
    for (InstallmentSnapshot i : open) {
      if (left.signum() <= 0) {
        break;
      }
      BigDecimal take = left.min(i.remaining());
      out.put(i.id(), take);
      left = left.subtract(take);
    }
    if (left.signum() > 0) {
      throw new IllegalArgumentException("waiver is larger than the open installments");
    }
    return out;
  }
}
