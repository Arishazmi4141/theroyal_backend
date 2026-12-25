package com.theroyal.report.render;

import static com.theroyal.report.ReportFixtures.report;
import static com.theroyal.report.ReportFixtures.row;
import static org.assertj.core.api.Assertions.assertThat;

import com.theroyal.report.model.Report;
import com.theroyal.report.model.ReportColumn;
import com.theroyal.report.model.ReportRow;
import com.theroyal.settings.value.BusinessProfile;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellType;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.xssf.usermodel.XSSFSheet;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;

class ReportXlsxRendererTest {

  private final ReportXlsxRenderer renderer = new ReportXlsxRenderer();
  private final BusinessProfile business = new BusinessProfile("The Royal", null, null, null);

  @Test
  void writesTypedCellsUnderTheHeader() throws IOException {
    Report r =
        report(
            List.of(
                row("DL-2026-00001", LocalDate.of(2026, 12, 2), 2, "9999999999.99", "95.5"),
                row("=HYPERLINK(\"x\")", LocalDate.of(2026, 12, 3), 1, "-250.50", null)),
            true);
    try (XSSFWorkbook wb =
        new XSSFWorkbook(new ByteArrayInputStream(renderer.render(r, business)))) {
      XSSFSheet sheet = wb.getSheetAt(0);
      assertThat(sheet.getSheetName()).isEqualTo("Daily collections");
      assertThat(sheet.getRow(0).getCell(0).getStringCellValue()).isEqualTo("The Royal");
      assertThat(sheet.getRow(1).getCell(0).getStringCellValue()).isEqualTo("Daily collections");
      assertThat(sheet.getRow(2).getCell(0).getStringCellValue())
          .isEqualTo("01-12-2026 to 07-12-2026");
      assertThat(sheet.getRow(3).getCell(0).getStringCellValue()).isEqualTo("Loan type: Daily");

      int header = find(sheet, "Loan");
      Row h = sheet.getRow(header);
      assertThat(h.getCell(3).getStringCellValue()).isEqualTo("Amount");
      Row first = sheet.getRow(header + 1);
      assertThat(first.getCell(0).getStringCellValue()).isEqualTo("DL-2026-00001");
      assertThat(first.getCell(1).getLocalDateTimeCellValue().toLocalDate())
          .isEqualTo(LocalDate.of(2026, 12, 2));
      assertThat(first.getCell(2).getNumericCellValue()).isEqualTo(2);
      assertThat(exact(first.getCell(3))).isEqualByComparingTo("9999999999.99");
      assertThat(first.getCell(3).getCellStyle().getDataFormatString())
          .isEqualTo(ReportXlsxRenderer.MONEY_FORMAT);
      assertThat(exact(first.getCell(4))).isEqualByComparingTo("95.5");

      Row second = sheet.getRow(header + 2);
      assertThat(second.getCell(0).getCellType())
          .as("text is never a formula")
          .isEqualTo(CellType.STRING);
      assertThat(exact(second.getCell(3))).isEqualByComparingTo("-250.50");
      assertThat(second.getCell(4)).isNull();

      Row totals = sheet.getRow(header + 3);
      assertThat(totals.getCell(0).getStringCellValue()).isEqualTo("Total");
      assertThat(exact(totals.getCell(3))).isEqualByComparingTo("-250.50");
      assertThat(wb.getFontAt(totals.getCell(3).getCellStyle().getFontIndex()).getBold()).isTrue();

      assertThat((int) sheet.getPaneInformation().getHorizontalSplitPosition())
          .isEqualTo(header + 1);
      assertThat(sheet.getCTWorksheet().getAutoFilter().getRef())
          .isEqualTo("A" + (header + 1) + ":E" + (header + 3));
      assertThat(new DataFormatter().formatCellValue(first.getCell(1))).isEqualTo("02-12-2026");
      assertThat(find(sheet, "Receipts count on their payment date.")).isGreaterThan(header);
    }
  }

  @Test
  void statementRowsAndFixedOrderReportsHaveNoFilter() throws IOException {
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
                    .build()),
            null,
            List.of(),
            com.theroyal.report.ReportFixtures.GENERATED,
            false);
    try (XSSFWorkbook wb =
        new XSSFWorkbook(new ByteArrayInputStream(renderer.render(statement, business)))) {
      XSSFSheet sheet = wb.getSheetAt(0);
      int header = find(sheet, "Item");
      assertThat(sheet.getRow(header + 1).getCell(0).getStringCellValue()).isEqualTo("Income");
      assertThat(exact(sheet.getRow(header + 2).getCell(1))).isEqualByComparingTo("4000.00");
      assertThat(sheet.getCTWorksheet().isSetAutoFilter()).isFalse();
    }
  }

  /** The stored number read back as the decimal Excel would display. */
  private static BigDecimal exact(Cell cell) {
    return new BigDecimal(Double.toString(cell.getNumericCellValue()));
  }

  private static int find(Sheet sheet, String text) {
    for (Row row : sheet) {
      Cell c = row.getCell(0);
      if (c != null && c.getCellType() == CellType.STRING && c.getStringCellValue().equals(text)) {
        return row.getRowNum();
      }
    }
    return -1;
  }
}
