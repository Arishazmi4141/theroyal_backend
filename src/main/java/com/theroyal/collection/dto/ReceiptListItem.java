package com.theroyal.collection.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** A collection in a list (admin list, loan payments, collector history). */
public record ReceiptListItem(
    String receiptNumber,
    String status,
    LocalDate paymentDate,
    Instant postedAt,
    BigDecimal amount,
    String method,
    boolean backdated,
    String loanNumber,
    String loanType,
    String customerRef,
    String customerName,
    String collectedBy,
    boolean collectedByMe,
    boolean reversalRequested) {}
