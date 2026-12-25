package com.theroyal.collection.service;

import com.theroyal.collection.dto.AllocationLine;
import com.theroyal.collection.dto.ReceiptResponse;
import com.theroyal.common.money.Rupees;
import com.theroyal.common.pdf.PdfFonts;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.settings.service.SettingsService;
import com.theroyal.settings.value.BusinessProfile;
import java.awt.Color;
import java.io.ByteArrayOutputStream;
import java.math.BigDecimal;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import org.openpdf.text.Document;
import org.openpdf.text.DocumentException;
import org.openpdf.text.Element;
import org.openpdf.text.Font;
import org.openpdf.text.PageSize;
import org.openpdf.text.Paragraph;
import org.openpdf.text.Phrase;
import org.openpdf.text.Rectangle;
import org.openpdf.text.pdf.BaseFont;
import org.openpdf.text.pdf.PdfPCell;
import org.openpdf.text.pdf.PdfPTable;
import org.openpdf.text.pdf.PdfWriter;
import org.springframework.stereotype.Service;

/**
 * The printable receipt (BR-08): A6, Noto Sans embedded so the ₹ sign prints, the same figures as
 * the receipt API. It is rendered from the caller's view of the receipt, so a collector's PDF has
 * no principal/interest split either.
 */
@Service
public class ReceiptPdfService {

  static final int MAX_ALLOCATION_ROWS = 8;

  private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy");
  private static final DateTimeFormatter DATE_TIME =
      DateTimeFormatter.ofPattern("dd-MM-yyyy, hh:mm a", Locale.ENGLISH);

  private static final Color NAVY = new Color(0x0B, 0x15, 0x30);
  private static final Color MUTED = new Color(0x5B, 0x64, 0x78);
  private static final Color BORDER = new Color(0xE4, 0xE7, 0xEE);
  private static final Color DANGER = new Color(0xC2, 0x41, 0x3A);
  private static final Color GOLD = new Color(0xB8, 0x95, 0x4A);

  /** A rendered receipt and the file name to download it as. */
  public record Pdf(String fileName, byte[] bytes) {}

  private final CollectionQueryService queries;
  private final SettingsService settings;
  private final BaseFont regular;
  private final BaseFont bold;

  public ReceiptPdfService(CollectionQueryService queries, SettingsService settings) {
    this.queries = queries;
    this.settings = settings;
    this.regular = PdfFonts.load(PdfFonts.REGULAR);
    this.bold = PdfFonts.load(PdfFonts.BOLD);
  }

  /** The caller's receipt as a PDF; the same scope rule as the receipt API (404 outside it). */
  public Pdf pdf(String receiptNumber, AuthenticatedUser me, ClientInfo client) {
    ReceiptResponse r = queries.detail(receiptNumber, me, client);
    return new Pdf(r.receiptNumber() + ".pdf", render(r, settings.businessProfile()));
  }

  /** A collection receipt, or a receipt for money recovered after a write-off (spec §12). */
  public enum Kind {
    PAYMENT,
    RECOVERY
  }

  public byte[] render(ReceiptResponse r, BusinessProfile business) {
    return render(r, business, Kind.PAYMENT);
  }

  /**
   * A recovery receipt has its own heading, no installment lines and no balance: the loan was
   * written off, so the money is not set against a balance.
   */
  public byte[] render(ReceiptResponse r, BusinessProfile business, Kind kind) {
    boolean recovery = kind == Kind.RECOVERY;
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    Document doc = new Document(PageSize.A6, 22, 22, 22, 22);
    try {
      PdfWriter.getInstance(doc, out);
      doc.addTitle("Receipt " + r.receiptNumber());
      doc.addCreator(business.name());
      doc.open();

      doc.add(centered(business.name(), new Font(bold, 13, Font.NORMAL, NAVY), 0));
      String contact = joinNonBlank(business.address(), business.phone());
      if (!contact.isEmpty()) {
        doc.add(centered(contact, new Font(regular, 7, Font.NORMAL, MUTED), 1));
      }
      doc.add(rule(GOLD, 8));
      doc.add(
          centered(
              recovery ? "RECOVERY RECEIPT" : "PAYMENT RECEIPT",
              new Font(bold, 8, Font.NORMAL, MUTED),
              2));
      if ("REVERSED".equals(r.status())) {
        String when =
            r.reversal() == null ? "" : " on " + r.reversal().reversedAt().atZone(IST).format(DATE);
        doc.add(
            centered(
                "REVERSED" + when + " — not a valid receipt",
                new Font(bold, 8, Font.NORMAL, DANGER),
                2));
      }

      PdfPTable facts = table(new float[] {34, 66});
      row(facts, "Receipt no.", r.receiptNumber());
      row(facts, recovery ? "Recovery date" : "Payment date", r.paymentDate().format(DATE));
      row(
          facts,
          "Recorded",
          r.postedAt().atZone(IST).format(DATE_TIME).replace("AM", "am").replace("PM", "pm"));
      row(facts, "Customer", r.customerName() + " (" + r.customerRef() + ")");
      row(facts, "Loan", r.loanNumber() + (recovery ? " (written off)" : ""));
      row(
          facts,
          "Method",
          method(r.method()) + (r.referenceNo() == null ? "" : " · " + r.referenceNo()));
      if (r.collectedBy() != null) {
        row(facts, "Collected by", r.collectedBy());
      }
      if (r.backdated()) {
        row(facts, "Back-dated", r.backdateReason());
      }
      doc.add(facts);

      doc.add(rule(BORDER, 6));
      PdfPTable amount = table(new float[] {50, 50});
      amountRow(amount, "Amount received", r.amount(), new Font(bold, 15, Font.NORMAL, NAVY));
      if (!recovery) {
        amountRow(
            amount,
            "Balance after this payment",
            r.outstandingAfter(),
            new Font(bold, 9, Font.NORMAL, NAVY));
      }
      doc.add(amount);

      if (!r.allocations().isEmpty()) {
        doc.add(rule(BORDER, 6));
        doc.add(new Paragraph("Applied to installments", new Font(bold, 7, Font.NORMAL, MUTED)));
        doc.add(allocations(r.allocations()));
      }

      doc.add(rule(BORDER, 6));
      String footer =
          business.receiptFooter() == null || business.receiptFooter().isBlank()
              ? "Thank you."
              : business.receiptFooter();
      doc.add(centered(footer, new Font(regular, 7.5f, Font.NORMAL, NAVY), 0));
      doc.add(
          centered(
              "Computer-generated receipt. No signature required.",
              new Font(regular, 6, Font.NORMAL, MUTED),
              2));
    } catch (DocumentException e) {
      throw new IllegalStateException("receipt could not be rendered", e);
    } finally {
      if (doc.isOpen()) {
        doc.close();
      }
    }
    return out.toByteArray();
  }

  /** Whether the embedded fonts can print a character (tests: the ₹ sign). */
  boolean canPrint(char c) {
    return regular.charExists(c) && bold.charExists(c);
  }

  private PdfPTable allocations(List<AllocationLine> lines) {
    PdfPTable t = table(new float[] {42, 22, 36});
    Font f = new Font(regular, 7, Font.NORMAL, NAVY);
    int shown = Math.min(lines.size(), MAX_ALLOCATION_ROWS);
    for (int i = 0; i < shown; i++) {
      AllocationLine l = lines.get(i);
      t.addCell(cell(l.dueDate().format(DATE) + "  #" + l.seq(), f, Element.ALIGN_LEFT));
      t.addCell(
          cell(kind(l.kind()), new Font(regular, 6.5f, Font.NORMAL, MUTED), Element.ALIGN_LEFT));
      t.addCell(cell(Rupees.format(l.amount()), f, Element.ALIGN_RIGHT));
    }
    if (lines.size() > shown) {
      BigDecimal rest =
          lines.subList(shown, lines.size()).stream()
              .map(AllocationLine::amount)
              .reduce(BigDecimal.ZERO, BigDecimal::add);
      PdfPCell more =
          cell(
              "+ " + (lines.size() - shown) + " more installments",
              new Font(regular, 6.5f, Font.NORMAL, MUTED),
              Element.ALIGN_LEFT);
      more.setColspan(2);
      t.addCell(more);
      t.addCell(cell(Rupees.format(rest), f, Element.ALIGN_RIGHT));
    }
    return t;
  }

  private void row(PdfPTable t, String label, String value) {
    t.addCell(cell(label, new Font(regular, 7, Font.NORMAL, MUTED), Element.ALIGN_LEFT));
    t.addCell(cell(value, new Font(regular, 7.5f, Font.NORMAL, NAVY), Element.ALIGN_LEFT));
  }

  private void amountRow(PdfPTable t, String label, BigDecimal value, Font valueFont) {
    PdfPCell l = cell(label, new Font(regular, 7.5f, Font.NORMAL, MUTED), Element.ALIGN_LEFT);
    l.setVerticalAlignment(Element.ALIGN_MIDDLE);
    t.addCell(l);
    t.addCell(cell(Rupees.format(value), valueFont, Element.ALIGN_RIGHT));
  }

  private static PdfPTable table(float[] widths) {
    PdfPTable t = new PdfPTable(widths);
    t.setWidthPercentage(100);
    t.setSpacingBefore(2);
    return t;
  }

  private static PdfPCell cell(String text, Font font, int align) {
    PdfPCell c = new PdfPCell(new Phrase(text, font));
    c.setBorder(Rectangle.NO_BORDER);
    c.setHorizontalAlignment(align);
    c.setPaddingTop(1.5f);
    c.setPaddingBottom(1.5f);
    c.setPaddingLeft(0);
    c.setPaddingRight(0);
    return c;
  }

  private static Paragraph centered(String text, Font font, int spacingAfter) {
    Paragraph p = new Paragraph(text, font);
    p.setAlignment(Element.ALIGN_CENTER);
    p.setSpacingAfter(spacingAfter);
    return p;
  }

  /** A full-width line, drawn as a table border so it lines up with the tables. */
  private static PdfPTable rule(Color color, int spacing) {
    PdfPTable t = new PdfPTable(1);
    t.setWidthPercentage(100);
    t.setSpacingBefore(spacing / 2);
    t.setSpacingAfter(spacing);
    PdfPCell c = new PdfPCell();
    c.setBorder(Rectangle.BOTTOM);
    c.setBorderColorBottom(color);
    c.setBorderWidthBottom(0.6f);
    c.setFixedHeight(0.6f);
    c.setPadding(0);
    t.addCell(c);
    return t;
  }

  private static String method(String method) {
    return switch (method) {
      case "CASH" -> "Cash";
      case "UPI" -> "UPI";
      case "BANK_TRANSFER" -> "Bank transfer";
      default -> "Other";
    };
  }

  private static String kind(String kind) {
    return switch (kind) {
      case "ARREARS" -> "pending";
      case "DUE_TODAY" -> "due that day";
      default -> "advance";
    };
  }

  private static String joinNonBlank(String a, String b) {
    StringBuilder s = new StringBuilder();
    for (String x : new String[] {a, b}) {
      if (x != null && !x.isBlank()) {
        if (!s.isEmpty()) {
          s.append(" · ");
        }
        s.append(x.strip());
      }
    }
    return s.toString();
  }
}
