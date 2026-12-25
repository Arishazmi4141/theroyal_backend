package com.theroyal.accounting.service;

import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.money.Rupees;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;

/** Rules shared by cash movements and expenses. */
public final class MoneyEvents {

  /** Entering an older book entry is allowed, like a back-dated loan (D-60). */
  public static final int MAX_YEARS_BACK = 10;

  private MoneyEvents() {}

  /** The business date of an entry: today by default, never in the future. */
  public static LocalDate date(LocalDate given, LocalDate today, String field) {
    if (given == null) {
      return today;
    }
    if (given.isAfter(today)) {
      throw ValidationFailedException.of(field, "must not be in the future");
    }
    if (given.isBefore(today.minusYears(MAX_YEARS_BACK))) {
      throw ValidationFailedException.of(
          field, "must not be more than " + MAX_YEARS_BACK + " years ago");
    }
    return given;
  }

  /** {@code BALANCE_GOES_NEGATIVE} when paying {@code amount} out of {@code balance}. */
  public static Map<String, String> balanceWarning(
      String accountName, BigDecimal balance, BigDecimal amount) {
    Map<String, String> warnings = new LinkedHashMap<>();
    if (balance.compareTo(amount) < 0) {
      warnings.put(
          "BALANCE_GOES_NEGATIVE",
          accountName
              + " holds "
              + Rupees.format(balance)
              + " in the books; after this it shows "
              + Rupees.format(balance.subtract(amount))
              + ". Record the missing capital or transfer first if the books are behind.");
    }
    return warnings;
  }
}
