package com.theroyal.report.render;

import static org.assertj.core.api.Assertions.assertThat;

import com.theroyal.report.model.ColumnKind;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;

class ReportTextTest {

  @Test
  void formatsEachKindForPrint() {
    assertThat(ReportText.format(new BigDecimal("1234567.5"), ColumnKind.MONEY))
        .isEqualTo("₹12,34,567.50");
    assertThat(ReportText.format(new BigDecimal("-250.00"), ColumnKind.MONEY))
        .isEqualTo("-₹250.00");
    assertThat(ReportText.format(new BigDecimal("95.5"), ColumnKind.PERCENT)).isEqualTo("95.5%");
    assertThat(ReportText.format(1234567, ColumnKind.COUNT)).isEqualTo("12,34,567");
    assertThat(ReportText.format(-12, ColumnKind.COUNT)).isEqualTo("-12");
    assertThat(ReportText.format(7L, ColumnKind.COUNT)).isEqualTo("7");
    assertThat(ReportText.format(LocalDate.of(2026, 12, 6), ColumnKind.DATE))
        .isEqualTo("06-12-2026");
    assertThat(ReportText.format("=1+1", ColumnKind.TEXT)).isEqualTo("=1+1");
    assertThat(ReportText.format(null, ColumnKind.MONEY)).isEmpty();
  }

  @Test
  void timestampsArePrintedInIndianTime() {
    OffsetDateTime utc = OffsetDateTime.of(2026, 12, 6, 19, 0, 0, 0, ZoneOffset.UTC);
    assertThat(ReportText.format(utc, ColumnKind.DATE_TIME)).isEqualTo("07-12-2026, 12:30 AM");
  }

  @Test
  void periodLabels() {
    LocalDate d = LocalDate.of(2026, 12, 7);
    assertThat(ReportText.period(null, d)).isEqualTo("As of 07-12-2026");
    assertThat(ReportText.period(d, d)).isEqualTo("07-12-2026");
    assertThat(ReportText.period(d.withDayOfMonth(1), d)).isEqualTo("01-12-2026 to 07-12-2026");
  }
}
