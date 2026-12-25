package com.theroyal.collection.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * One collection with its allocations. The principal/interest split is admin only (docs/04 §4):
 * collectors get the record without those fields. {@code collectedBy} is hidden from a collector
 * for payments recorded by someone else. {@code outstandingAfter} is the loan's balance right after
 * this payment, as printed on the receipt.
 */
public record ReceiptResponse(
    String receiptNumber,
    String status,
    LocalDate paymentDate,
    Instant postedAt,
    BigDecimal amount,
    BigDecimal outstandingAfter,
    String method,
    String referenceNo,
    String notes,
    boolean backdated,
    String backdateReason,
    String loanNumber,
    String loanType,
    UUID customerId,
    String customerRef,
    String customerName,
    String collectedBy,
    boolean collectedByMe,
    @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal principalPortion,
    @JsonInclude(JsonInclude.Include.NON_NULL) BigDecimal interestPortion,
    List<AllocationLine> allocations,
    Reversal reversal,
    String pendingReversalRequestId) {

  public record Reversal(Instant reversedAt, String reason, String reversedBy) {}
}
