package com.theroyal.recovery.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theroyal.accounting.dto.CashOrBank;
import com.theroyal.collection.dto.ReceiptResponse;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.recovery.dto.RecoveryResponse;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Recovery date rule and the receipt it prints (spec §12). */
class RecoveryRulesTest {

  private static final LocalDate TODAY = LocalDate.of(2026, 12, 8);

  @Test
  void dateDefaultsToTodayAndStaysBetweenTheWriteOffAndToday() {
    LocalDate writtenOff = LocalDate.of(2026, 12, 1);
    assertThat(RecoveryService.date(null, TODAY, writtenOff)).isEqualTo(TODAY);
    assertThat(RecoveryService.date(writtenOff, TODAY, writtenOff)).isEqualTo(writtenOff);
    assertThatThrownBy(() -> RecoveryService.date(TODAY.plusDays(1), TODAY, writtenOff))
        .isInstanceOf(ValidationFailedException.class);
    assertThatThrownBy(() -> RecoveryService.date(writtenOff.minusDays(1), TODAY, writtenOff))
        .isInstanceOf(ValidationFailedException.class);
  }

  @Test
  void receiptLayoutHasNoBalanceSplitOrInstallments() {
    RecoveryResponse r =
        new RecoveryResponse(
            UUID.randomUUID(),
            "RC-261208-0003",
            "REVERSED",
            TODAY,
            Instant.parse("2026-12-08T05:00:00Z"),
            new BigDecimal("1500.00"),
            "CASH",
            CashOrBank.CASH,
            null,
            "Paid by the guarantor",
            false,
            null,
            "DL-2026-00001",
            "DAILY",
            UUID.randomUUID(),
            "TR-C-00001",
            "Asha Verma",
            "Owner",
            "JV-2026-000010",
            new RecoveryResponse.Reversal(
                Instant.parse("2026-12-08T06:00:00Z"), "Entered twice", "Owner", "JV-2026-11"));
    ReceiptResponse receipt = RecoveryReceipts.asReceipt(r);
    assertThat(receipt.receiptNumber()).isEqualTo("RC-261208-0003");
    assertThat(receipt.paymentDate()).isEqualTo(TODAY);
    assertThat(receipt.amount()).isEqualByComparingTo("1500.00");
    assertThat(receipt.outstandingAfter()).isNull();
    assertThat(receipt.principalPortion()).isNull();
    assertThat(receipt.allocations()).isEmpty();
    assertThat(receipt.collectedBy()).isEqualTo("Owner");
    assertThat(receipt.reversal().reason()).isEqualTo("Entered twice");
  }
}
