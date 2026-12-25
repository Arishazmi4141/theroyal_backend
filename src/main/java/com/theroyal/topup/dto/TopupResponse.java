package com.theroyal.topup.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** A top-up with its loan and decision (A-21 list and detail, E-15 "My requests"). */
public record TopupResponse(
    UUID id,
    String status,
    String loanNumber,
    String loanType,
    String customerRef,
    String customerName,
    BigDecimal requestedAmount,
    String reason,
    Instant requestedAt,
    String requestedBy,
    BigDecimal amount,
    BigDecimal interestAmount,
    BigDecimal installmentAmount,
    LocalDate effectiveDate,
    String disbursementMethod,
    Instant decidedAt,
    String decidedBy,
    String decisionNote) {}
