package com.theroyal.recovery.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * GET /loans/{loanNumber}/recoveries: what was written off and waived, what has been recovered
 * since (posted recoveries only) and every recovery receipt, newest first.
 */
public record LoanRecoveries(
    String loanNumber,
    String status,
    Instant writtenOffAt,
    BigDecimal principalWrittenOff,
    BigDecimal interestWaived,
    BigDecimal recovered,
    List<RecoveryResponse> recoveries) {}
