package com.theroyal.auth.password;

import java.security.SecureRandom;
import org.springframework.stereotype.Component;

/**
 * Temporary passwords shown once to an admin (docs/08 §2.4): 12 characters without look-alikes
 * (0/O, 1/l/I), always with letters and digits, so they satisfy {@link PasswordPolicy}.
 */
@Component
public class TemporaryPasswordGenerator {

  static final int LENGTH = 12;
  private static final String LETTERS = "abcdefghjkmnpqrstuvwxyzABCDEFGHJKLMNPQRSTUVWXYZ";
  private static final String DIGITS = "23456789";
  private static final String ALL = LETTERS + DIGITS;

  private final SecureRandom random = new SecureRandom();

  public String generate() {
    char[] chars = new char[LENGTH];
    chars[0] = LETTERS.charAt(random.nextInt(LETTERS.length()));
    chars[1] = DIGITS.charAt(random.nextInt(DIGITS.length()));
    for (int i = 2; i < LENGTH; i++) {
      chars[i] = ALL.charAt(random.nextInt(ALL.length()));
    }
    // Fisher–Yates so the guaranteed letter/digit are not always first.
    for (int i = LENGTH - 1; i > 0; i--) {
      int j = random.nextInt(i + 1);
      char tmp = chars[i];
      chars[i] = chars[j];
      chars[j] = tmp;
    }
    return new String(chars);
  }
}
