package com.theroyal.report.render;

import static com.theroyal.report.ReportFixtures.report;
import static com.theroyal.report.ReportFixtures.row;
import static org.assertj.core.api.Assertions.assertThat;

import com.theroyal.report.model.ColumnKind;
import com.theroyal.report.model.Report;
import com.theroyal.report.model.ReportColumn;
import com.theroyal.report.model.ReportRow;
import com.theroyal.settings.value.BusinessProfile;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.openpdf.text.pdf.PdfReader;

class ReportPdfRendererTest {

  private final ReportPdfRenderer renderer = new ReportPdfRenderer();
  private final BusinessProfile business = new BusinessProfile("The Royal", null, null, null);

  @Test
  void printsHeaderSummaryRowsTotalsAndNotesWithTheRupeeSign() throws IOException {
    Report r =
        report(
            List.of(
                row("DL-2026-00001", LocalDate.of(2026, 12, 2), 2, "123456.00", "95.5"),
                row("DL-2026-00002", LocalDate.of(2026, 12, 3), 1, "-250.50", null)),
            true);
    byte[] pdf = renderer.render(r, business);
    assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
    String text = text(pdf);
    assertThat(text)
        .contains("The Royal")
        .contains("Daily collections")
        .contains("01-12-2026 to 07-12-2026")
        .contains("Loan type: Daily")
        .contains("Generated 07-12-2026, 10:30 AM (IST)")
        .contains("Net collected")
        .contains("₹1,23,456.00")
        .contains("-₹250.50")
        .contains("95.5%")
        .contains("02-12-2026")
        .contains("Total")
        .contains("Receipts count on their payment date.");
    assertThat(text.replace(" ", "")).contains("Page1of1");
  }

  @Test
  void repeatsTheHeaderAndNumbersEveryPage() throws IOException {
    List<ReportRow> rows = new ArrayList<>();
    for (int i = 0; i < 1200; i++) {
      rows.add(row("DL-" + i, LocalDate.of(2026, 12, 1), i, "10.00", null));
    }
    byte[] pdf = renderer.render(report(rows, true), business);
    PdfReader reader = new PdfReader(pdf);
    int pages = reader.getNumberOfPages();
    reader.close();
    assertThat(pages).isGreaterThan(2);
    String text = text(pdf);
    assertThat(text.replace(" ", ""))
        .contains("Page1of" + pages)
        .contains("Page" + pages + "of" + pages)
        .doesNotContain("of" + (pages + 1));
    assertThat(text.split("Receipts", -1).length - 1)
        .as("column header on every page (plus the note)")
        .isGreaterThanOrEqualTo(pages);
    assertThat(text).contains("DL-0").contains("DL-1199");
  }

  @Test
  void statementsShowSectionsAndAnEmptyReportSaysSo() throws IOException {
    Report statement =
        new Report(
            "profit-loss",
            "Profit and loss",
            LocalDate.of(2026, 12, 1),
            LocalDate.of(2026, 12, 7),
            List.of(),
            List.of(),
            List.of(ReportColumn.text("item", "Item"), ReportColumn.money("current", "Amount")),
            List.of(
                ReportRow.section().put("item", "Income").build(),
                ReportRow.line()
                    .put("item", "Interest income (cash)")
                    .put("current", new BigDecimal("4000.00"))
                    .build(),
                ReportRow.total()
                    .put("item", "Net realised profit")
                    .put("current", new BigDecimal("-500.00"))
                    .build()),
            null,
            List.of(),
            com.theroyal.report.ReportFixtures.GENERATED,
            false);
    assertThat(text(renderer.render(statement, business)))
        .contains("Income")
        .contains("Interest income (cash)")
        .contains("₹4,000.00")
        .contains("Net realised profit")
        .contains("-₹500.00");
    assertThat(text(renderer.render(report(List.of(), true), business)))
        .contains("No records for this period and these filters.");
    assertThat(ColumnKind.values()).hasSize(6);
  }

  static String text(byte[] pdf) throws IOException {
    return com.theroyal.report.ReportFixtures.pdfText(pdf);
  }
}
