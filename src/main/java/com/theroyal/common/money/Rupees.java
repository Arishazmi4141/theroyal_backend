package com.theroyal.common.money;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * Formats amounts for text the backend writes itself (summaries, receipts): ₹ sign, Indian digit
 * grouping, always two decimals, e.g. {@code ₹1,23,456.00} (docs/09 §10).
 */
public final class Rupees {

  private Rupees() {}

  public static String format(BigDecimal amount) {
    return (amount.signum() < 0 ? "-₹" : "₹") + digits(amount.abs());
  }

  /** The number without the sign, e.g. {@code 1,23,456.00}. */
  public static String digits(BigDecimal amount) {
    String plain = amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    int dot = plain.indexOf('.');
    String whole = plain.substring(0, dot);
    String paise = plain.substring(dot);
    if (whole.length() <= 3) {
      return whole + paise;
    }
    String last3 = whole.substring(whole.length() - 3);
    String rest = whole.substring(0, whole.length() - 3);
    StringBuilder grouped = new StringBuilder();
    int first = rest.length() % 2;
    if (first > 0) {
      grouped.append(rest, 0, first);
    }
    for (int i = first; i < rest.length(); i += 2) {
      if (grouped.length() > 0) {
        grouped.append(',');
      }
      grouped.append(rest, i, i + 2);
    }
    return grouped + "," + last3 + paise;
  }
}
