package com.theroyal.recovery.dto;

import com.theroyal.accounting.dto.CashOrBank;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * One recovery after write-off: a receipt for money that is income (4200), not a repayment. {@code
 * paidInto} is the business account it went to.
 */
public record RecoveryResponse(
    UUID publicId,
    String receiptNumber,
    String status,
    LocalDate recoveryDate,
    Instant postedAt,
    BigDecimal amount,
    String method,
    CashOrBank paidInto,
    String referenceNo,
    String notes,
    boolean backdated,
    String backdateReason,
    String loanNumber,
    String loanType,
    UUID customerId,
    String customerRef,
    String customerName,
    String recordedBy,
    String journalNo,
    Reversal reversal) {

  public record Reversal(Instant reversedAt, String reason, String reversedBy, String journalNo) {}
}
