package com.theroyal.report.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

/** The comparison period of the profit and loss statement. */
class FinanceReportsTest {

  @Test
  void wholeMonthsCompareWithTheSameNumberOfMonthsBefore() {
    assertThat(FinanceReports.previous(d(2026, 11, 1), d(2026, 11, 30)))
        .containsExactly(d(2026, 10, 1), d(2026, 10, 31));
    assertThat(FinanceReports.previous(d(2026, 1, 1), d(2026, 3, 31)))
        .containsExactly(d(2025, 10, 1), d(2025, 12, 31));
    assertThat(FinanceReports.previous(d(2026, 1, 1), d(2026, 12, 31)))
        .containsExactly(d(2025, 1, 1), d(2025, 12, 31));
    assertThat(FinanceReports.previous(d(2024, 3, 1), d(2024, 3, 31)))
        .containsExactly(d(2024, 2, 1), d(2024, 2, 29));
  }

  @Test
  void monthToDateComparesWithTheSameDaysOfThePreviousMonth() {
    assertThat(FinanceReports.previous(d(2026, 12, 1), d(2026, 12, 7)))
        .containsExactly(d(2026, 11, 1), d(2026, 11, 7));
    assertThat(FinanceReports.previous(d(2026, 3, 1), d(2026, 3, 30)))
        .as("clipped to February's length")
        .containsExactly(d(2026, 2, 1), d(2026, 2, 28));
  }

  @Test
  void otherPeriodsCompareWithTheSameNumberOfDaysBefore() {
    assertThat(FinanceReports.previous(d(2026, 12, 5), d(2026, 12, 7)))
        .containsExactly(d(2026, 12, 2), d(2026, 12, 4));
    assertThat(FinanceReports.previous(d(2026, 11, 15), d(2026, 12, 14)))
        .containsExactly(d(2026, 10, 16), d(2026, 11, 14));
  }

  private static LocalDate d(int y, int m, int day) {
    return LocalDate.of(y, m, day);
  }
}
