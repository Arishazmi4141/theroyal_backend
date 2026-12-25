package com.theroyal.dashboard.controller;

import com.theroyal.common.error.ValidationFailedException;
import java.util.Locale;

/** Query values accepted in either case ({@code day} or {@code DAY}). */
public final class DashboardParams {

  private DashboardParams() {}

  public static <E extends Enum<E>> E parse(Class<E> type, String value, String field, E fallback) {
    if (value == null || value.isBlank()) {
      return fallback;
    }
    try {
      return Enum.valueOf(type, value.strip().toUpperCase(Locale.ROOT));
    } catch (IllegalArgumentException e) {
      throw ValidationFailedException.of(field, "unknown value '" + value.strip() + "'");
    }
  }
}
