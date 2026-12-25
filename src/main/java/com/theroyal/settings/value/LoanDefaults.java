package com.theroyal.settings.value;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import java.time.DayOfWeek;
import java.util.EnumSet;
import java.util.Set;

/**
 * {@code loan.defaults}: values that prefill new loan products and loans (A-29 tab 3). A loan
 * copies them at creation; changing them never alters an existing loan.
 */
public record LoanDefaults(
    @NotNull @Valid Daily daily, @NotNull @Valid Weekly weekly, @NotNull @Valid Monthly monthly) {

  /**
   * @param collectionDays OD-3: all seven days
   * @param graceDays [PROVISIONAL Q-29] default 3
   * @param firstDueOffsetDays [PROVISIONAL Q-39] first due = disbursement + 1 day
   */
  public record Daily(
      @NotEmpty Set<@NotNull DayOfWeek> collectionDays,
      @NotNull @Min(0) @Max(90) Integer graceDays,
      @NotNull @Min(0) @Max(30) Integer firstDueOffsetDays) {

    public Daily {
      collectionDays =
          collectionDays == null
                  || collectionDays.isEmpty()
                  || collectionDays.stream().anyMatch(java.util.Objects::isNull)
              ? collectionDays
              : EnumSet.copyOf(collectionDays);
    }
  }

  /**
   * @param graceDays [PROVISIONAL Q-29] default 3
   */
  public record Weekly(@NotNull @Min(0) @Max(90) Integer graceDays) {}

  /**
   * @param graceDays [PROVISIONAL Q-29] default 7
   * @param bulletTermDays spec §4.4: bullet due 30 days after disbursement by default
   */
  public record Monthly(
      @NotNull @Min(0) @Max(90) Integer graceDays,
      @NotNull @Min(1) @Max(3660) Integer bulletTermDays) {}
}
