package com.theroyal.accounting.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theroyal.common.error.ValidationFailedException;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class MoneyEventsTest {

  static final LocalDate TODAY = LocalDate.of(2026, 12, 7);

  @Test
  void dateDefaultsToTodayAndIsNeverInTheFuture() {
    assertThat(MoneyEvents.date(null, TODAY, "date")).isEqualTo(TODAY);
    assertThat(MoneyEvents.date(TODAY.minusYears(10), TODAY, "date"))
        .isEqualTo(TODAY.minusYears(10));
    assertThatThrownBy(() -> MoneyEvents.date(TODAY.plusDays(1), TODAY, "date"))
        .isInstanceOfSatisfying(
            ValidationFailedException.class,
            e -> assertThat(e.details().get(0).field()).isEqualTo("date"));
    assertThatThrownBy(() -> MoneyEvents.date(TODAY.minusYears(10).minusDays(1), TODAY, "x"))
        .isInstanceOf(ValidationFailedException.class);
  }

  @Test
  void warnsOnlyWhenTheBalanceWouldGoNegative() {
    assertThat(
            MoneyEvents.balanceWarning("Bank", new BigDecimal("500.00"), new BigDecimal("500.00")))
        .isEmpty();
    assertThat(
            MoneyEvents.balanceWarning("Bank", new BigDecimal("500.00"), new BigDecimal("500.01")))
        .containsKey("BALANCE_GOES_NEGATIVE")
        .hasEntrySatisfying(
            "BALANCE_GOES_NEGATIVE", m -> assertThat(m).contains("₹500.00").contains("-₹0.01"));
  }
}
