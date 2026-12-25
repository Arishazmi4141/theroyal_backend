package com.theroyal.loan.calculation;

import java.math.BigDecimal;
import java.math.RoundingMode;

/** Money and rate checks shared by the calculators (spec §2). Values are never rounded silently. */
public final class Amounts {

  /** Largest value of NUMERIC(14,2). */
  public static final BigDecimal MAX_MONEY = new BigDecimal("999999999999.99");

  /** Largest value of NUMERIC(9,4). */
  public static final BigDecimal MAX_RATE = new BigDecimal("99999.9999");

  /** Zero with money scale, so a zero amount is always written as "0.00". */
  public static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);

  public static final BigDecimal HUNDRED = new BigDecimal("100");

  private Amounts() {}

  /** A positive amount with at most 2 decimals, returned at scale 2. */
  public static BigDecimal positiveMoney(BigDecimal value, String field) {
    BigDecimal v = money(value, field);
    if (v.signum() <= 0) {
      throw new IllegalTermsException(field, "AMOUNT_NOT_POSITIVE", "must be greater than 0");
    }
    return v;
  }

  /** A non-negative amount with at most 2 decimals, returned at scale 2. */
  public static BigDecimal money(BigDecimal value, String field) {
    if (value == null) {
      throw new IllegalTermsException(field, "REQUIRED", "is required");
    }
    if (value.signum() < 0) {
      throw new IllegalTermsException(field, "AMOUNT_NEGATIVE", "must not be negative");
    }
    if (value.stripTrailingZeros().scale() > 2) {
      throw new IllegalTermsException(field, "TOO_MANY_DECIMALS", "allows at most 2 decimals");
    }
    BigDecimal v = value.setScale(2, RoundingMode.UNNECESSARY);
    return withinRange(v, field);
  }

  /** A non-negative rate with at most 4 decimals, returned at scale 4. */
  public static BigDecimal rate(BigDecimal value, String field) {
    if (value == null) {
      throw new IllegalTermsException(field, "REQUIRED", "is required");
    }
    if (value.signum() < 0) {
      throw new IllegalTermsException(field, "AMOUNT_NEGATIVE", "must not be negative");
    }
    if (value.stripTrailingZeros().scale() > 4) {
      throw new IllegalTermsException(field, "TOO_MANY_DECIMALS", "allows at most 4 decimals");
    }
    if (value.compareTo(MAX_RATE) > 0) {
      throw new IllegalTermsException(field, "RATE_TOO_LARGE", "is too large");
    }
    return value.setScale(4, RoundingMode.UNNECESSARY);
  }

  public static BigDecimal withinRange(BigDecimal value, String field) {
    if (value.compareTo(MAX_MONEY) > 0) {
      throw new IllegalTermsException(field, "AMOUNT_TOO_LARGE", "is too large");
    }
    return value;
  }

  public static boolean isWholeRupee(BigDecimal value) {
    return value.stripTrailingZeros().scale() <= 0;
  }

  /** Total interest as a percentage of principal, 4 decimals HALF_UP (for product caps). */
  public static BigDecimal interestPercent(BigDecimal interest, BigDecimal principal) {
    return interest.multiply(HUNDRED).divide(principal, 4, RoundingMode.HALF_UP);
  }
}
