package com.theroyal.renewal.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** One renewal (A-20 list; REN-03 links on both loans). */
public record RenewalResponse(
    UUID id,
    String mode,
    LocalDate renewalDate,
    String oldLoanNumber,
    String newLoanNumber,
    String loanType,
    String customerRef,
    String customerName,
    BigDecimal oldOutstanding,
    BigDecimal waivedAmount,
    BigDecimal carriedForwardAmount,
    BigDecimal netCashDisbursed,
    BigDecimal interestRealizedViaRenewal,
    String settlementReceiptNumber,
    String reason,
    String createdBy,
    Instant createdAt) {}
