package com.theroyal.collection.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** A reversal request with the receipt it concerns (A-13 queue, E-15 "My requests"). */
public record ReversalRequestResponse(
    UUID id,
    String type,
    String status,
    String reason,
    Instant requestedAt,
    String requestedBy,
    Instant decidedAt,
    String decidedBy,
    String decisionNote,
    String receiptNumber,
    String paymentStatus,
    LocalDate paymentDate,
    BigDecimal amount,
    String method,
    String loanNumber,
    String customerName) {}
