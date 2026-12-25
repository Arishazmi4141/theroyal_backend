package com.theroyal.report.render;

import com.theroyal.report.model.ColumnKind;
import com.theroyal.report.model.Report;
import com.theroyal.report.model.ReportColumn;
import com.theroyal.report.model.ReportRow;
import com.theroyal.report.model.RowStyle;
import com.theroyal.report.model.SummaryItem;
import com.theroyal.settings.value.BusinessProfile;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.apache.poi.ss.usermodel.BorderStyle;
import org.apache.poi.ss.usermodel.Cell;
import org.apache.poi.ss.usermodel.CellStyle;
import org.apache.poi.ss.usermodel.FillPatternType;
import org.apache.poi.ss.usermodel.Font;
import org.apache.poi.ss.usermodel.HorizontalAlignment;
import org.apache.poi.ss.usermodel.IndexedColors;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.ss.usermodel.Sheet;
import org.apache.poi.ss.util.CellRangeAddress;
import org.apache.poi.ss.util.WorkbookUtil;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Component;

/**
 * A report as an Excel workbook (BR-09, D-11): one sheet with the same header, summary, table,
 * totals and notes as the PDF. Amounts, counts, percentages and dates are real typed cells so the
 * owner can sum and filter them; text is always written as text, never as a formula.
 *
 * <p>Amounts leave {@code BigDecimal} only here, at the file boundary, because an Excel number is a
 * binary double. NUMERIC(14,2) has at most 14 significant digits, so every amount is stored as the
 * double that reads back as the same two-decimal value; nothing is computed with it.
 */
@Component
public class ReportXlsxRenderer {

  /** Positive amounts with ₹; negative ones red with a minus sign (never colour alone). */
  static final String MONEY_FORMAT = "\"₹\"#,##0.00;[Red]-\"₹\"#,##0.00";

  private static final Map<ColumnKind, Integer> WIDTHS =
      new EnumMap<>(
          Map.of(
              ColumnKind.TEXT, 24,
              ColumnKind.MONEY, 16,
              ColumnKind.COUNT, 10,
              ColumnKind.PERCENT, 11,
              ColumnKind.DATE, 12,
              ColumnKind.DATE_TIME, 20));

  public byte[] render(Report report, BusinessProfile business) {
    try (XSSFWorkbook wb = new XSSFWorkbook();
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      wb.getProperties().getCoreProperties().setTitle(report.title());
      wb.getProperties().getCoreProperties().setCreator(business.name());
      Styles styles = new Styles(wb);
      Sheet sheet = wb.createSheet(WorkbookUtil.createSafeSheetName(report.title()));
      List<ReportColumn> columns = report.columns();
      for (int i = 0; i < columns.size(); i++) {
        sheet.setColumnWidth(i, WIDTHS.get(columns.get(i).kind()) * 256);
      }

      int r = 0;
      text(sheet.createRow(r++), 0, business.name(), styles.brand);
      text(sheet.createRow(r++), 0, report.title(), styles.title);
      text(sheet.createRow(r++), 0, ReportText.period(report.from(), report.to()), styles.muted);
      if (!report.filters().isEmpty()) {
        text(
            sheet.createRow(r++),
            0,
            report.filters().stream()
                .map(f -> f.label() + ": " + f.value())
                .collect(Collectors.joining("   ·   ")),
            styles.muted);
      }
      text(
          sheet.createRow(r++),
          0,
          "Generated " + ReportText.format(report.generatedAt(), ColumnKind.DATE_TIME) + " (IST)",
          styles.muted);
      r++;
      for (SummaryItem item : report.summary()) {
        Row row = sheet.createRow(r++);
        text(row, 0, item.label(), styles.muted);
        value(row, 1, item.value(), item.kind(), styles, true);
      }
      if (!report.summary().isEmpty()) {
        r++;
      }

      int headerRow = r;
      Row header = sheet.createRow(r++);
      for (int i = 0; i < columns.size(); i++) {
        ReportColumn c = columns.get(i);
        text(header, i, c.label(), styles.header(c.kind()));
      }
      for (ReportRow row : report.rows()) {
        writeRow(sheet.createRow(r++), columns, row, styles);
      }
      int lastData = r - 1;
      if (report.totals() != null) {
        writeRow(sheet.createRow(r++), columns, report.totals(), styles);
      }
      sheet.createFreezePane(0, headerRow + 1);
      if (report.sortable() && lastData > headerRow) {
        sheet.setAutoFilter(new CellRangeAddress(headerRow, lastData, 0, columns.size() - 1));
      }
      r++;
      for (String note : report.notes()) {
        text(sheet.createRow(r++), 0, note, styles.muted);
      }
      wb.write(out);
      return out.toByteArray();
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    }
  }

  private static void writeRow(
      Row target, List<ReportColumn> columns, ReportRow row, Styles styles) {
    if (row.style() == RowStyle.SECTION) {
      text(target, 0, String.valueOf(row.get(columns.getFirst().key())), styles.section);
      return;
    }
    boolean total = row.style() == RowStyle.TOTAL;
    for (int i = 0; i < columns.size(); i++) {
      ReportColumn c = columns.get(i);
      Object v = row.get(c.key());
      if (i == 0 && total && v == null) {
        text(target, 0, "Total", styles.text(true));
      } else {
        value(target, i, v, c.kind(), styles, total);
      }
    }
  }

  private static void value(
      Row row, int col, Object v, ColumnKind kind, Styles styles, boolean bold) {
    if (v == null) {
      if (bold) {
        row.createCell(col).setCellStyle(styles.text(true));
      }
      return;
    }
    Cell cell = row.createCell(col);
    switch (kind) {
      case MONEY, PERCENT -> cell.setCellValue(((BigDecimal) v).doubleValue());
      case COUNT -> cell.setCellValue(((Number) v).longValue());
      case DATE -> cell.setCellValue((LocalDate) v);
      case DATE_TIME ->
          cell.setCellValue(
              ((OffsetDateTime) v).atZoneSameInstant(ReportText.IST).toLocalDateTime());
      case TEXT -> cell.setCellValue(v.toString());
    }
    cell.setCellStyle(styles.of(kind, bold));
  }

  private static void text(Row row, int col, String value, CellStyle style) {
    Cell cell = row.createCell(col);
    cell.setCellValue(value);
    cell.setCellStyle(style);
  }

  /** Cell styles are workbook-wide and limited in number, so each is created once. */
  private static final class Styles {

    final CellStyle brand;
    final CellStyle title;
    final CellStyle muted;
    final CellStyle section;
    private final Map<ColumnKind, CellStyle> headers = new EnumMap<>(ColumnKind.class);
    private final Map<ColumnKind, CellStyle> plain = new EnumMap<>(ColumnKind.class);
    private final Map<ColumnKind, CellStyle> bold = new EnumMap<>(ColumnKind.class);

    Styles(XSSFWorkbook wb) {
      Font brandFont = wb.createFont();
      brandFont.setBold(true);
      brandFont.setFontHeightInPoints((short) 14);
      brand = wb.createCellStyle();
      brand.setFont(brandFont);
      Font titleFont = wb.createFont();
      titleFont.setBold(true);
      titleFont.setFontHeightInPoints((short) 12);
      title = wb.createCellStyle();
      title.setFont(titleFont);
      Font mutedFont = wb.createFont();
      mutedFont.setColor(IndexedColors.GREY_50_PERCENT.getIndex());
      muted = wb.createCellStyle();
      muted.setFont(mutedFont);
      Font boldFont = wb.createFont();
      boldFont.setBold(true);
      section = wb.createCellStyle();
      section.setFont(boldFont);
      section.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
      section.setFillPattern(FillPatternType.SOLID_FOREGROUND);
      short money = wb.createDataFormat().getFormat(MONEY_FORMAT);
      short percent = wb.createDataFormat().getFormat("0.0\"%\"");
      short count = wb.createDataFormat().getFormat("#,##0");
      short date = wb.createDataFormat().getFormat("dd-mm-yyyy");
      short dateTime = wb.createDataFormat().getFormat("dd-mm-yyyy hh:mm AM/PM");
      for (ColumnKind kind : ColumnKind.values()) {
        short format =
            switch (kind) {
              case MONEY -> money;
              case PERCENT -> percent;
              case COUNT -> count;
              case DATE -> date;
              case DATE_TIME -> dateTime;
              case TEXT -> 0;
            };
        HorizontalAlignment align =
            switch (kind) {
              case MONEY, PERCENT, COUNT -> HorizontalAlignment.RIGHT;
              default -> HorizontalAlignment.LEFT;
            };
        CellStyle p = wb.createCellStyle();
        p.setDataFormat(format);
        p.setAlignment(align);
        plain.put(kind, p);
        CellStyle b = wb.createCellStyle();
        b.cloneStyleFrom(p);
        b.setFont(boldFont);
        b.setBorderTop(BorderStyle.THIN);
        bold.put(kind, b);
        CellStyle h = wb.createCellStyle();
        h.setFont(boldFont);
        h.setAlignment(align);
        h.setFillForegroundColor(IndexedColors.GREY_25_PERCENT.getIndex());
        h.setFillPattern(FillPatternType.SOLID_FOREGROUND);
        h.setBorderBottom(BorderStyle.THIN);
        h.setWrapText(true);
        headers.put(kind, h);
      }
    }

    CellStyle of(ColumnKind kind, boolean isBold) {
      return (isBold ? bold : plain).get(kind);
    }

    CellStyle text(boolean isBold) {
      return of(ColumnKind.TEXT, isBold);
    }

    CellStyle header(ColumnKind kind) {
      return headers.get(kind);
    }
  }
}
