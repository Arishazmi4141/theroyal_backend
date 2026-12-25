package com.theroyal.report.render;

import com.theroyal.common.pdf.PdfFonts;
import com.theroyal.report.model.ColumnKind;
import com.theroyal.report.model.Report;
import com.theroyal.report.model.ReportColumn;
import com.theroyal.report.model.ReportRow;
import com.theroyal.report.model.RowStyle;
import com.theroyal.report.model.SummaryItem;
import com.theroyal.settings.value.BusinessProfile;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Collectors;
import org.openpdf.text.Document;
import org.openpdf.text.DocumentException;
import org.openpdf.text.Element;
import org.openpdf.text.Font;
import org.openpdf.text.PageSize;
import org.openpdf.text.Paragraph;
import org.openpdf.text.Phrase;
import org.openpdf.text.Rectangle;
import org.openpdf.text.pdf.BaseFont;
import org.openpdf.text.pdf.ColumnText;
import org.openpdf.text.pdf.PdfContentByte;
import org.openpdf.text.pdf.PdfPCell;
import org.openpdf.text.pdf.PdfPTable;
import org.openpdf.text.pdf.PdfPageEventHelper;
import org.openpdf.text.pdf.PdfTemplate;
import org.openpdf.text.pdf.PdfWriter;
import org.springframework.stereotype.Component;

/**
 * A report as a PDF (BR-09, D-11): A4, landscape beyond seven columns, Noto Sans embedded so ₹
 * prints, the header row repeated on every page and "Page n of N" in the footer. Negative amounts
 * are red and keep their minus sign (never colour alone).
 */
@Component
public class ReportPdfRenderer {

  private static final Color NAVY = new Color(0x0B, 0x15, 0x30);
  private static final Color TEXT = new Color(0x14, 0x1A, 0x2E);
  private static final Color MUTED = new Color(0x5B, 0x64, 0x78);
  private static final Color BORDER = new Color(0xE4, 0xE7, 0xEE);
  private static final Color HEADER_BG = new Color(0xF3, 0xF5, 0xF9);
  private static final Color SECTION_BG = new Color(0xF7, 0xF8, 0xFB);
  private static final Color DANGER = new Color(0xC2, 0x41, 0x3A);
  private static final Color GOLD = new Color(0xB8, 0x95, 0x4A);

  /** Rows added to the document at a time, so a long table does not stay in memory. */
  private static final int CHUNK = 500;

  private final BaseFont regular;
  private final BaseFont bold;

  public ReportPdfRenderer() {
    this.regular = PdfFonts.load(PdfFonts.REGULAR);
    this.bold = PdfFonts.load(PdfFonts.BOLD);
  }

  public byte[] render(Report report, BusinessProfile business) {
    try {
      return write(report, business);
    } catch (DocumentException e) {
      throw new IllegalStateException("report could not be rendered", e);
    }
  }

  private byte[] write(Report report, BusinessProfile business) throws DocumentException {
    List<ReportColumn> columns = report.columns();
    boolean landscape = columns.size() > 7;
    int size = columns.size() > 10 ? 70 : 80; // tenths of a point
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    Document doc = new Document(landscape ? PageSize.A4.rotate() : PageSize.A4, 28, 28, 28, 36);
    PdfWriter writer = PdfWriter.getInstance(doc, out);
    writer.setPageEvent(new Footer(report.title(), business.name()));
    doc.addTitle(report.title());
    doc.addCreator(business.name());
    doc.open();

    doc.add(paragraph(business.name(), font(bold, 140, NAVY), 2));
    doc.add(paragraph(report.title(), font(bold, 120, TEXT), 2));
    doc.add(paragraph(ReportText.period(report.from(), report.to()), font(regular, 85, MUTED), 1));
    if (!report.filters().isEmpty()) {
      doc.add(
          paragraph(
              report.filters().stream()
                  .map(f -> f.label() + ": " + f.value())
                  .collect(Collectors.joining("   ·   ")),
              font(regular, 85, MUTED),
              1));
    }
    doc.add(
        paragraph(
            "Generated " + ReportText.format(report.generatedAt(), ColumnKind.DATE_TIME) + " (IST)",
            font(regular, 85, MUTED),
            8));
    if (!report.summary().isEmpty()) {
      doc.add(summary(report.summary()));
    }

    PdfPTable table = new PdfPTable(widths(columns));
    table.setWidthPercentage(100);
    table.setHeaderRows(1);
    table.setComplete(false);
    for (ReportColumn c : columns) {
      PdfPCell cell = cell(c.label(), font(bold, size, TEXT), align(c.kind()));
      cell.setBackgroundColor(HEADER_BG);
      cell.setBorderWidthBottom(0.8f);
      cell.setBorderColorBottom(MUTED);
      table.addCell(cell);
    }
    int added = 0;
    for (ReportRow row : report.rows()) {
      addRow(table, columns, row, size);
      if (++added % CHUNK == 0) {
        doc.add(table);
      }
    }
    if (report.rows().isEmpty()) {
      PdfPCell empty =
          cell("No records for this period and these filters.", font(regular, size, MUTED), 0);
      empty.setColspan(columns.size());
      empty.setHorizontalAlignment(Element.ALIGN_CENTER);
      empty.setPaddingTop(10);
      empty.setPaddingBottom(10);
      table.addCell(empty);
    }
    if (report.totals() != null) {
      addRow(table, columns, report.totals(), size);
    }
    table.setComplete(true);
    table.setSpacingAfter(6);
    doc.add(table);

    for (String note : report.notes()) {
      doc.add(paragraph(note, font(regular, 75, MUTED), 0));
    }
    doc.close();
    return out.toByteArray();
  }

  private void addRow(PdfPTable table, List<ReportColumn> columns, ReportRow row, int size) {
    if (row.style() == RowStyle.SECTION) {
      PdfPCell cell =
          cell(String.valueOf(row.get(columns.getFirst().key())), font(bold, size, NAVY), 0);
      cell.setColspan(columns.size());
      cell.setBackgroundColor(SECTION_BG);
      table.addCell(cell);
      return;
    }
    boolean total = row.style() == RowStyle.TOTAL;
    for (int i = 0; i < columns.size(); i++) {
      ReportColumn c = columns.get(i);
      Object value = row.get(c.key());
      String text = ReportText.format(value, c.kind());
      if (i == 0 && total && text.isEmpty()) {
        text = "Total";
      }
      boolean negative = value instanceof BigDecimal b && b.signum() < 0;
      Font f = font(total ? bold : regular, size, negative ? DANGER : TEXT);
      PdfPCell cell = cell(text, f, align(c.kind()));
      if (total) {
        cell.setBorderWidthTop(0.8f);
        cell.setBorderColorTop(MUTED);
      }
      table.addCell(cell);
    }
  }

  private PdfPTable summary(List<SummaryItem> items) {
    int perRow = Math.min(items.size(), 5);
    PdfPTable t = new PdfPTable(perRow);
    t.setWidthPercentage(100);
    t.setSpacingAfter(10);
    for (SummaryItem item : items) {
      Phrase p = new Phrase();
      p.add(new Phrase(item.label() + "\n", font(regular, 75, MUTED)));
      boolean negative = item.value() instanceof BigDecimal b && b.signum() < 0;
      String value = ReportText.format(item.value(), item.kind());
      p.add(new Phrase(value.isEmpty() ? "—" : value, font(bold, 110, negative ? DANGER : NAVY)));
      PdfPCell cell = new PdfPCell(p);
      cell.setBorder(Rectangle.LEFT);
      cell.setBorderWidthLeft(2);
      cell.setBorderColorLeft(GOLD);
      cell.setPaddingLeft(6);
      cell.setPaddingBottom(4);
      t.addCell(cell);
    }
    int rest = items.size() % perRow;
    for (int i = 0; rest > 0 && i < perRow - rest; i++) {
      PdfPCell blank = new PdfPCell(new Phrase(""));
      blank.setBorder(Rectangle.NO_BORDER);
      t.addCell(blank);
    }
    return t;
  }

  private static float[] widths(List<ReportColumn> columns) {
    float[] w = new float[columns.size()];
    for (int i = 0; i < w.length; i++) {
      w[i] =
          switch (columns.get(i).kind()) {
            case TEXT -> i == 0 ? 1.8f : 1.7f;
            case MONEY -> 1.35f;
            case COUNT -> 0.75f;
            case PERCENT -> 0.85f;
            case DATE -> 1.15f;
            case DATE_TIME -> 1.5f;
          };
    }
    return w;
  }

  private static int align(ColumnKind kind) {
    return switch (kind) {
      case MONEY, COUNT, PERCENT -> Element.ALIGN_RIGHT;
      default -> Element.ALIGN_LEFT;
    };
  }

  private static PdfPCell cell(String text, Font font, int align) {
    PdfPCell cell = new PdfPCell(new Phrase(text, font));
    cell.setHorizontalAlignment(align);
    cell.setBorder(Rectangle.BOTTOM);
    cell.setBorderColorBottom(BORDER);
    cell.setBorderWidthBottom(0.5f);
    cell.setPaddingTop(3);
    cell.setPaddingBottom(4);
    cell.setPaddingLeft(4);
    cell.setPaddingRight(4);
    return cell;
  }

  private static Paragraph paragraph(String text, Font font, int spacingAfter) {
    Paragraph p = new Paragraph(text, font);
    p.setSpacingAfter(spacingAfter);
    return p;
  }

  /** A font of {@code tenths} tenths of a point (ints: floating point is banned in signatures). */
  private static Font font(BaseFont base, int tenths, Color color) {
    return new Font(base, tenths / 10f, Font.NORMAL, color);
  }

  /** "Business · Title" on the left and "Page n of N" on the right of every page. */
  private final class Footer extends PdfPageEventHelper {

    private final String left;
    private PdfTemplate total;

    Footer(String title, String business) {
      this.left = business + " · " + title;
    }

    @Override
    public void onOpenDocument(PdfWriter writer, Document document) {
      total = writer.getDirectContent().createTemplate(40, 12);
    }

    @Override
    public void onEndPage(PdfWriter writer, Document document) {
      PdfContentByte cb = writer.getDirectContent();
      Font f = font(regular, 75, MUTED);
      float y = document.bottom() - 18;
      ColumnText.showTextAligned(
          cb, Element.ALIGN_LEFT, new Phrase(left, f), document.left(), y, 0);
      String page = "Page " + writer.getPageNumber() + " of ";
      float width = regular.getWidthPoint(page, 75 / 10f);
      float x = document.right() - 24 - width;
      ColumnText.showTextAligned(cb, Element.ALIGN_LEFT, new Phrase(page, f), x, y, 0);
      cb.addTemplate(total, x + width, y);
    }

    @Override
    public void onCloseDocument(PdfWriter writer, Document document) {
      ColumnText.showTextAligned(
          total,
          Element.ALIGN_LEFT,
          new Phrase(
              // at close the counter has already moved past the last page
              String.valueOf(writer.getPageNumber() - 1), font(regular, 75, MUTED)),
          0,
          0,
          0);
    }
  }
}
