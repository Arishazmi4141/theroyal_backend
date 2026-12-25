package com.theroyal.dashboard.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theroyal.common.error.ValidationFailedException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class PeriodsTest {

  static final LocalDate TODAY = LocalDate.of(2026, 12, 7); // a Monday

  @Test
  void defaultsToThisMonthSoFarAndRefusesTheFuture() {
    assertThat(Periods.resolve(null, null, TODAY))
        .containsExactly(LocalDate.of(2026, 12, 1), TODAY);
    assertThat(Periods.resolve(null, LocalDate.of(2026, 11, 15), TODAY))
        .containsExactly(LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 15));
    assertThatThrownBy(() -> Periods.resolve(null, TODAY.plusDays(1), TODAY))
        .isInstanceOf(ValidationFailedException.class);
    assertThatThrownBy(() -> Periods.resolve(TODAY, TODAY.minusDays(1), TODAY))
        .isInstanceOf(ValidationFailedException.class);
    assertThatThrownBy(() -> Periods.resolve(TODAY.minusYears(11), TODAY, TODAY))
        .isInstanceOf(ValidationFailedException.class);
  }

  @Test
  void bucketsAreClippedToTheRangeAndKeyedByTheirFirstDay() {
    // Wed 2 Dec .. Mon 14 Dec: weeks start on Monday (30 Nov, 7 Dec, 14 Dec).
    List<Periods.Bucket> weeks =
        Periods.buckets(LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 14), Granularity.WEEK);
    assertThat(weeks)
        .containsExactly(
            new Periods.Bucket(
                LocalDate.of(2026, 11, 30), LocalDate.of(2026, 12, 2), LocalDate.of(2026, 12, 6)),
            new Periods.Bucket(
                LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 7), LocalDate.of(2026, 12, 13)),
            new Periods.Bucket(
                LocalDate.of(2026, 12, 14),
                LocalDate.of(2026, 12, 14),
                LocalDate.of(2026, 12, 14)));
    List<Periods.Bucket> months =
        Periods.buckets(LocalDate.of(2024, 1, 31), LocalDate.of(2024, 3, 1), Granularity.MONTH);
    assertThat(months)
        .extracting(Periods.Bucket::end)
        .containsExactly(
            LocalDate.of(2024, 1, 31), LocalDate.of(2024, 2, 29), LocalDate.of(2024, 3, 1));
    assertThat(Periods.buckets(TODAY, TODAY, Granularity.YEAR)).hasSize(1);
    assertThat(Periods.buckets(TODAY.minusDays(399), TODAY, Granularity.DAY)).hasSize(400);
    assertThatThrownBy(() -> Periods.buckets(TODAY.minusDays(400), TODAY, Granularity.DAY))
        .isInstanceOf(ValidationFailedException.class);
  }

  @Test
  void percentHasOneDecimalAndNoDivisionByZero() {
    assertThat(Periods.percent(new BigDecimal("1000.00"), new BigDecimal("200.00")))
        .isEqualByComparingTo("500.0");
    assertThat(Periods.percent(new BigDecimal("1.00"), new BigDecimal("3.00")).toPlainString())
        .isEqualTo("33.3");
    assertThat(Periods.percent(new BigDecimal("2.00"), new BigDecimal("3.00")).toPlainString())
        .isEqualTo("66.7");
    assertThat(Periods.percent(BigDecimal.ONE, BigDecimal.ZERO)).isNull();
    assertThat(Periods.percent(BigDecimal.ONE, null)).isNull();
  }
}
