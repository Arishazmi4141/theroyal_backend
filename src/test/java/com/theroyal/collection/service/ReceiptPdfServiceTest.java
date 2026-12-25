package com.theroyal.collection.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.theroyal.collection.dto.AllocationLine;
import com.theroyal.collection.dto.ReceiptResponse;
import com.theroyal.settings.value.BusinessProfile;
import java.io.IOException;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.PdfTextExtractor;

class ReceiptPdfServiceTest {

  private final ReceiptPdfService service = new ReceiptPdfService(null, null);
  private final BusinessProfile business =
      new BusinessProfile(
          "The Royal", "Main Market", "9876543210", "Thank you for paying on time.");

  @Test
  void embeddedFontsPrintTheRupeeSign() {
    assertThat(service.canPrint('₹')).isTrue();
  }

  @Test
  void rendersTheReceiptFigures() throws IOException {
    byte[] pdf = service.render(receipt("POSTED", lines(2), null), business);

    assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
    String text = text(pdf);
    assertThat(text)
        .contains("The Royal")
        .contains("RC-261207-0001")
        .contains("07-12-2026")
        .contains("Asha Verma (TR-C-00001)")
        .contains("DL-2026-00001")
        .contains("₹1,23,456.00")
        .contains("₹23,456.00")
        .contains("UPI · UTR123")
        .contains("Thank you for paying on time.")
        .doesNotContain("REVERSED");
  }

  @Test
  void aReversedReceiptSaysSo() throws IOException {
    ReceiptResponse.Reversal reversal =
        new ReceiptResponse.Reversal(
            Instant.parse("2026-12-08T05:00:00Z"), "Wrong customer", "Admin");
    String text = text(service.render(receipt("REVERSED", lines(1), reversal), business));
    assertThat(text).contains("REVERSED on 08-12-2026");
  }

  @Test
  void aRecoveryReceiptHasItsOwnHeadingAndNoBalance() throws IOException {
    String text =
        text(
            service.render(
                receipt("POSTED", List.of(), null), business, ReceiptPdfService.Kind.RECOVERY));
    assertThat(text)
        .contains("RECOVERY RECEIPT")
        .contains("Recovery date")
        .contains("DL-2026-00001 (written off)")
        .contains("₹1,23,456.00")
        .doesNotContain("PAYMENT RECEIPT")
        .doesNotContain("Balance after")
        .doesNotContain("Applied to installments");
  }

  @Test
  void longAllocationListsAreSummarised() throws IOException {
    String text = text(service.render(receipt("POSTED", lines(12), null), business));
    int hidden = 12 - ReceiptPdfService.MAX_ALLOCATION_ROWS;
    assertThat(text).contains("+ " + hidden + " more installments");
    // Rows past the limit are added up: 4 × ₹200.00.
    assertThat(text).contains("₹800.00");
  }

  private static List<AllocationLine> lines(int n) {
    List<AllocationLine> list = new ArrayList<>();
    for (int i = 1; i <= n; i++) {
      list.add(
          new AllocationLine(
              i,
              1,
              LocalDate.of(2026, 12, 1).plusDays(i - 1),
              new BigDecimal("200.00"),
              "ARREARS",
              true));
    }
    return list;
  }

  private static ReceiptResponse receipt(
      String status, List<AllocationLine> allocations, ReceiptResponse.Reversal reversal) {
    return new ReceiptResponse(
        "RC-261207-0001",
        status,
        LocalDate.of(2026, 12, 7),
        Instant.parse("2026-12-07T04:30:00Z"),
        new BigDecimal("123456.00"),
        new BigDecimal("23456.00"),
        "UPI",
        "UTR123",
        null,
        false,
        null,
        "DL-2026-00001",
        "DAILY",
        UUID.randomUUID(),
        "TR-C-00001",
        "Asha Verma",
        "Ravi Kumar",
        true,
        null,
        null,
        allocations,
        reversal,
        null);
  }

  private static String text(byte[] pdf) throws IOException {
    PdfReader reader = new PdfReader(pdf);
    try {
      StringBuilder s = new StringBuilder();
      PdfTextExtractor extractor = new PdfTextExtractor(reader);
      for (int page = 1; page <= reader.getNumberOfPages(); page++) {
        s.append(extractor.getTextFromPage(page)).append('\n');
      }
      return s.toString();
    } finally {
      reader.close();
    }
  }
}
