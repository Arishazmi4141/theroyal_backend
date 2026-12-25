package com.theroyal.user;

import java.util.Locale;
import java.util.regex.Pattern;

/** Username rules (V2 CHECK): 3–40 of a-z 0-9 . _ - starting with a letter or digit. */
public final class Usernames {

  public static final String RULE = "use 3-40 characters: a-z, 0-9, '.', '_' or '-'";
  private static final Pattern VALID = Pattern.compile("[a-z0-9][a-z0-9._-]{2,39}");

  private Usernames() {}

  /** Lower-case, trimmed; the stored form of every username. */
  public static String normalize(String raw) {
    return raw == null ? "" : raw.strip().toLowerCase(Locale.ROOT);
  }

  public static boolean isValid(String normalized) {
    return VALID.matcher(normalized).matches();
  }
}
