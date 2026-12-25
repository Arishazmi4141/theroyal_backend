package com.theroyal.recovery.service;

import com.theroyal.collection.dto.ReceiptResponse;
import com.theroyal.collection.service.ReceiptPdfService;
import com.theroyal.recovery.dto.RecoveryResponse;
import com.theroyal.settings.service.SettingsService;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The printable recovery receipt (BR-08), laid out like a collection receipt. */
@Service
public class RecoveryReceipts {

  private final RecoveryQueryService queries;
  private final ReceiptPdfService pdf;
  private final SettingsService settings;

  public RecoveryReceipts(
      RecoveryQueryService queries, ReceiptPdfService pdf, SettingsService settings) {
    this.queries = queries;
    this.pdf = pdf;
    this.settings = settings;
  }

  @Transactional(readOnly = true)
  public ReceiptPdfService.Pdf pdf(String receiptNumber) {
    RecoveryResponse r = queries.get(receiptNumber);
    return new ReceiptPdfService.Pdf(
        r.receiptNumber() + ".pdf",
        pdf.render(asReceipt(r), settings.businessProfile(), ReceiptPdfService.Kind.RECOVERY));
  }

  static ReceiptResponse asReceipt(RecoveryResponse r) {
    return new ReceiptResponse(
        r.receiptNumber(),
        r.status(),
        r.recoveryDate(),
        r.postedAt(),
        r.amount(),
        null,
        r.method(),
        r.referenceNo(),
        r.notes(),
        r.backdated(),
        r.backdateReason(),
        r.loanNumber(),
        r.loanType(),
        r.customerId(),
        r.customerRef(),
        r.customerName(),
        r.recordedBy(),
        false,
        null,
        null,
        List.of(),
        r.reversal() == null
            ? null
            : new ReceiptResponse.Reversal(
                r.reversal().reversedAt(), r.reversal().reason(), r.reversal().reversedBy()),
        null);
  }
}
