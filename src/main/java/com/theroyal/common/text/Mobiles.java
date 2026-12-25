package com.theroyal.common.text;

import com.theroyal.common.error.ValidationFailedException;
import java.util.regex.Pattern;

/**
 * Indian mobile numbers: accepts "98765 43210", "+91-98765-43210", "098765 43210" and stores the 10
 * digits (first digit 6–9), which is also what the database checks.
 */
public final class Mobiles {

  private static final Pattern VALID = Pattern.compile("[6-9]\\d{9}");

  private Mobiles() {}

  /**
   * @return the 10-digit form, or null when {@code raw} is blank and {@code required} is false
   * @throws ValidationFailedException naming {@code field} when the number is not valid
   */
  public static String normalize(String raw, String field, boolean required) {
    if (raw == null || raw.isBlank()) {
      if (required) {
        throw ValidationFailedException.of(field, "is required");
      }
      return null;
    }
    String digits = raw.replaceAll("[\\s\\-().]", "");
    if (digits.startsWith("+91")) {
      digits = digits.substring(3);
    } else if (digits.length() == 12 && digits.startsWith("91")) {
      digits = digits.substring(2);
    } else if (digits.length() == 11 && digits.startsWith("0")) {
      digits = digits.substring(1);
    }
    if (!VALID.matcher(digits).matches()) {
      throw ValidationFailedException.of(field, "must be a 10-digit Indian mobile number");
    }
    return digits;
  }

  /** "98765 43210" → "98XXXXXX10", for logs. */
  public static String mask(String mobile) {
    if (mobile == null || mobile.length() < 4) {
      return "XXXX";
    }
    return mobile.substring(0, 2)
        + "X".repeat(mobile.length() - 4)
        + mobile.substring(mobile.length() - 2);
  }
}
