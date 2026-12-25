package com.theroyal.report.service;

import static com.theroyal.report.ReportFixtures.report;
import static com.theroyal.report.ReportFixtures.row;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.report.model.Report;
import com.theroyal.report.model.ReportRow;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReportSorterTest {

  private final Report report =
      report(
          List.of(
              row("dl-2", LocalDate.of(2026, 12, 2), 2, "100.00", null),
              row("DL-1", LocalDate.of(2026, 12, 3), 10, "2500.00", "50.0"),
              row("DL-3", null, 1, null, "120.5"),
              row("DL-4", LocalDate.of(2026, 12, 1), 3, "99.99", "7.0")),
          true);

  @Test
  void keepsTheReportOrderWithoutSort() {
    assertThat(loans(ReportSorter.sort(report, null)))
        .containsExactly("dl-2", "DL-1", "DL-3", "DL-4");
  }

  @Test
  void sortsByKindWithEmptyCellsLastBothWays() {
    assertThat(loans(ReportSorter.sort(report, "amount")))
        .containsExactly("DL-4", "dl-2", "DL-1", "DL-3");
    assertThat(loans(ReportSorter.sort(report, "amount,desc")))
        .containsExactly("DL-1", "dl-2", "DL-4", "DL-3");
    assertThat(loans(ReportSorter.sort(report, "receipts,DESC")))
        .containsExactly("DL-1", "DL-4", "dl-2", "DL-3");
    assertThat(loans(ReportSorter.sort(report, "date")))
        .containsExactly("DL-4", "dl-2", "DL-1", "DL-3");
    assertThat(loans(ReportSorter.sort(report, "efficiency,desc")))
        .containsExactly("DL-3", "DL-1", "DL-4", "dl-2");
    assertThat(loans(ReportSorter.sort(report, "loan")))
        .as("text ignores case")
        .containsExactly("DL-1", "dl-2", "DL-3", "DL-4");
  }

  @Test
  void refusesUnknownColumnsBadDirectionsAndFixedOrderReports() {
    assertThatThrownBy(() -> ReportSorter.sort(report, "password"))
        .isInstanceOf(ValidationFailedException.class);
    assertThatThrownBy(() -> ReportSorter.sort(report, "amount,up"))
        .isInstanceOf(ValidationFailedException.class);
    assertThatThrownBy(() -> ReportSorter.sort(report, "amount,asc,x"))
        .isInstanceOf(ValidationFailedException.class);
    assertThatThrownBy(() -> ReportSorter.sort(report(List.of(), false), "amount"))
        .isInstanceOf(ValidationFailedException.class);
  }

  private static List<Object> loans(List<ReportRow> rows) {
    return rows.stream().map(r -> r.get("loan")).toList();
  }
}
