package com.theroyal.report.service;

import static com.theroyal.report.ReportFixtures.report;
import static com.theroyal.report.ReportFixtures.row;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.report.dto.ReportPage;
import com.theroyal.report.model.ExportFormat;
import com.theroyal.report.model.Report;
import com.theroyal.report.model.ReportRow;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class ReportPagingTest {

  private final ReportService service =
      new ReportService(null, null, null, null, null, null, null, null, null, null, null);

  @Test
  void pagesSortedRowsAndKeepsTotalsForAllRows() {
    List<ReportRow> rows = new ArrayList<>();
    for (int i = 1; i <= 7; i++) {
      rows.add(row("L" + i, LocalDate.of(2026, 12, i), i, i + "00.00", null));
    }
    Report r = report(rows, true);
    ReportPage page = service.page(r, 1, 3, "receipts,desc");
    assertThat(page.view().rows()).extracting(x -> x.get("loan")).containsExactly("L4", "L3", "L2");
    assertThat(page.meta().totalElements()).isEqualTo(7);
    assertThat(page.meta().totalPages()).isEqualTo(3);
    assertThat(page.view().totals()).isEqualTo(r.totals());
    assertThat(service.page(r, 5, 3, null).view().rows()).isEmpty();
    assertThat(service.page(r, 0, null, null).meta().size()).isEqualTo(50);
    assertThat(service.page(report(List.of(), true), 0, 10, null).meta().totalPages()).isZero();
  }

  @Test
  void refusesBadPaging() {
    Report r = report(List.of(), true);
    assertThatThrownBy(() -> service.page(r, -1, 10, null))
        .isInstanceOf(ValidationFailedException.class);
    assertThatThrownBy(() -> service.page(r, 0, 101, null))
        .isInstanceOf(ValidationFailedException.class);
    assertThatThrownBy(() -> service.page(r, 0, 0, null))
        .isInstanceOf(ValidationFailedException.class);
  }

  @Test
  void fileNamesCarryTypeAndPeriod() {
    Report r = report(List.of(), true);
    assertThat(ReportService.fileName(r, ExportFormat.PDF))
        .isEqualTo("collections_2026-12-01_2026-12-07.pdf");
    Report asOf =
        new Report(
            "active-loans",
            "Active loans",
            null,
            LocalDate.of(2026, 12, 7),
            List.of(),
            List.of(),
            r.columns(),
            List.of(),
            null,
            List.of(),
            r.generatedAt(),
            true);
    assertThat(ReportService.fileName(asOf, ExportFormat.XLSX))
        .isEqualTo("active-loans_2026-12-07.xlsx");
  }
}
