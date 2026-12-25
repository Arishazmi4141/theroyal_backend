package com.theroyal.loan.calculation;

import java.time.DayOfWeek;
import java.util.Collection;
import java.util.EnumSet;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Weekdays on which daily installments fall (OD-3: all seven by default). Stored as {@code
 * MON,TUE,…} in Monday-first order; exposed in the API as {@link DayOfWeek} names.
 */
public final class CollectionDays {

  public static final Set<DayOfWeek> ALL = EnumSet.allOf(DayOfWeek.class);

  private CollectionDays() {}

  /** Canonical column value, e.g. {@code MON,WED,FRI}. */
  public static String format(Collection<DayOfWeek> days) {
    Set<DayOfWeek> set = validate(days);
    return set.stream().map(d -> d.name().substring(0, 3)).collect(Collectors.joining(","));
  }

  public static Set<DayOfWeek> parse(String value) {
    if (value == null || value.isBlank()) {
      return EnumSet.noneOf(DayOfWeek.class);
    }
    EnumSet<DayOfWeek> days = EnumSet.noneOf(DayOfWeek.class);
    for (String part : value.split(",")) {
      String code = part.strip().toUpperCase(Locale.ROOT);
      DayOfWeek day =
          ALL.stream()
              .filter(d -> d.name().startsWith(code) && code.length() == 3)
              .findFirst()
              .orElseThrow(() -> new IllegalArgumentException("unknown weekday: " + part));
      days.add(day);
    }
    return days;
  }

  /** At least one day; returns an ordered copy. */
  public static Set<DayOfWeek> validate(Collection<DayOfWeek> days) {
    if (days == null || days.isEmpty() || days.stream().anyMatch(Objects::isNull)) {
      throw new IllegalTermsException(
          "collectionDays", "REQUIRED", "choose at least one collection day");
    }
    return EnumSet.copyOf(days);
  }
}
