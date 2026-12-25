package com.theroyal.report;

import com.theroyal.report.model.ColumnKind;
import com.theroyal.report.model.FilterValue;
import com.theroyal.report.model.Report;
import com.theroyal.report.model.ReportColumn;
import com.theroyal.report.model.ReportRow;
import com.theroyal.report.model.SummaryItem;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.PdfTextExtractor;

/** Small reports for renderer and sorter tests. */
public final class ReportFixtures {

  public static final OffsetDateTime GENERATED =
      OffsetDateTime.of(2026, 12, 7, 10, 30, 0, 0, ZoneOffset.ofHoursMinutes(5, 30));

  private ReportFixtures() {}

  /** All text of a PDF, page by page. */
  public static String pdfText(byte[] pdf) throws IOException {
    PdfReader reader = new PdfReader(pdf);
    try {
      StringBuilder s = new StringBuilder();
      PdfTextExtractor extractor = new PdfTextExtractor(reader);
      for (int page = 1; page <= reader.getNumberOfPages(); page++) {
        s.append(extractor.getTextFromPage(page)).append(System.lineSeparator());
      }
      return s.toString();
    } finally {
      reader.close();
    }
  }

  public static List<ReportColumn> columns() {
    return List.of(
        ReportColumn.text("loan", "Loan"),
        ReportColumn.date("date", "Date"),
        ReportColumn.count("receipts", "Receipts"),
        ReportColumn.money("amount", "Amount"),
        ReportColumn.percent("efficiency", "Efficiency"));
  }

  public static ReportRow row(String loan, LocalDate date, Integer n, String amount, String pct) {
    return ReportRow.line()
        .put("loan", loan)
        .put("date", date)
        .put("receipts", n)
        .put("amount", amount == null ? null : new BigDecimal(amount))
        .put("efficiency", pct == null ? null : new BigDecimal(pct))
        .build();
  }

  public static Report report(List<ReportRow> rows, boolean sortable) {
    return new Report(
        "collections",
        "Daily collections",
        LocalDate.of(2026, 12, 1),
        LocalDate.of(2026, 12, 7),
        List.of(new FilterValue("Loan type", "Daily")),
        List.of(new SummaryItem("Net collected", new BigDecimal("123456.00"), ColumnKind.MONEY)),
        columns(),
        rows,
        ReportRow.total().put("receipts", 3).put("amount", new BigDecimal("-250.50")).build(),
        List.of("Receipts count on their payment date."),
        GENERATED,
        sortable);
  }
}
