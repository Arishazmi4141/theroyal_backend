package com.theroyal.common.text;

/** Small text clean-ups applied to user input before it is stored. */
public final class Texts {

  private Texts() {}

  /** Trims, collapses inner whitespace runs (incl. line breaks) to one space; blank → null. */
  public static String clean(String value) {
    if (value == null) {
      return null;
    }
    String cleaned = value.strip().replaceAll("\\s+", " ");
    return cleaned.isEmpty() ? null : cleaned;
  }

  /** Trims and keeps line breaks (for notes); blank → null. */
  public static String cleanMultiline(String value) {
    if (value == null) {
      return null;
    }
    String cleaned = value.strip().replace("\r\n", "\n");
    return cleaned.isEmpty() ? null : cleaned;
  }

  /** Escapes LIKE wildcards so user input is matched literally (escape character '\'). */
  public static String likeContains(String value) {
    String escaped = value.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    return "%" + escaped + "%";
  }
}
