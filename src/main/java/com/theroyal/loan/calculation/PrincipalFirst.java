package com.theroyal.loan.calculation;

import java.math.BigDecimal;

/**
 * OD-4 principal first, as a cumulative invariant (spec §5.2): {@code principalRecovered(C) =
 * min(C, P)}, {@code interestRecognized(C) = max(0, C − P)}. A posting stores the deltas, so
 * collections, reversals and renewal credits stay consistent by construction.
 */
public final class PrincipalFirst {

  /** Change in recovered principal and recognized interest; always sums to {@code Δ C}. */
  public record Split(BigDecimal principal, BigDecimal interest) {}

  private PrincipalFirst() {}

  public static BigDecimal principalRecovered(BigDecimal collected, BigDecimal principal) {
    return collected.min(principal).max(Amounts.ZERO);
  }

  public static BigDecimal interestRecognized(BigDecimal collected, BigDecimal principal) {
    return collected.subtract(principal).max(Amounts.ZERO);
  }

  /** Deltas for a posting that moves net collections from {@code before} to {@code after}. */
  public static Split split(BigDecimal principal, BigDecimal before, BigDecimal after) {
    BigDecimal dp =
        principalRecovered(after, principal).subtract(principalRecovered(before, principal));
    BigDecimal di =
        interestRecognized(after, principal).subtract(interestRecognized(before, principal));
    return new Split(dp, di);
  }
}
