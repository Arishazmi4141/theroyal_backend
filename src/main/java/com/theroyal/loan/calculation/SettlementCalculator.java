package com.theroyal.loan.calculation;

import java.math.BigDecimal;

/**
 * Early and full settlement (spec §11). The admin accepts a settlement amount {@code s} up to the
 * total outstanding; {@code s} is collected like any payment (principal first) and:
 *
 * <ul>
 *   <li>{@code s ≥ principal outstanding}: the rest of the balance is contract interest and is
 *       waived as a settlement discount (memo, no ledger), so the loan is left at ₹0;
 *   <li>{@code s < principal outstanding}: the shortfall is principal, which only a write-off can
 *       remove (spec §12); the loan stays open until the admin writes it off.
 * </ul>
 */
public final class SettlementCalculator {

  /**
   * What settling with {@code amount} does.
   *
   * @param principalPortion part of the amount that recovers principal
   * @param interestPortion part of the amount recognised as interest income
   * @param discount contract interest waived after the payment (0 when the amount pays everything)
   * @param writeOffRequired principal still owed after the payment, which needs a write-off
   * @param interestLeft contract interest still owed after the payment and discount (waived by the
   *     write-off, if one follows)
   */
  public record Outcome(
      BigDecimal amount,
      BigDecimal principalPortion,
      BigDecimal interestPortion,
      BigDecimal discount,
      BigDecimal writeOffRequired,
      BigDecimal interestLeft) {

    /** Nothing is left to pay after the settlement. */
    public boolean settlesInFull() {
      return writeOffRequired.signum() == 0;
    }
  }

  private SettlementCalculator() {}

  /**
   * @param principal {@code P}: original principal plus top-ups
   * @param collected net collected before the settlement
   * @param position the loan's current position
   * @param amount the settlement amount: {@code 0 < amount ≤ total outstanding}
   */
  public static Outcome settle(
      BigDecimal principal, BigDecimal collected, LoanPosition position, BigDecimal amount) {
    BigDecimal outstanding = position.totalOutstanding();
    if (amount.signum() <= 0 || amount.compareTo(outstanding) > 0) {
      throw new IllegalArgumentException("settlement amount outside (0, outstanding]");
    }
    PrincipalFirst.Split split = PrincipalFirst.split(principal, collected, collected.add(amount));
    BigDecimal principalLeft = position.principalOutstanding().subtract(split.principal());
    BigDecimal interestLeft = position.interestOutstanding().subtract(split.interest());
    if (principalLeft.signum() > 0) {
      return new Outcome(
          amount, split.principal(), split.interest(), Amounts.ZERO, principalLeft, interestLeft);
    }
    return new Outcome(
        amount, split.principal(), split.interest(), interestLeft, Amounts.ZERO, Amounts.ZERO);
  }
}
