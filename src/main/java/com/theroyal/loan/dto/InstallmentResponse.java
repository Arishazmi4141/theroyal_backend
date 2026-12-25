package com.theroyal.loan.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * One installment with its status at the as-of date (spec §7.1).
 *
 * @param expected the contract amount (never changes)
 * @param waived the part waived by an authorised adjustment; {@code remaining = expected − waived −
 *     allocated}
 */
public record InstallmentResponse(
    int seq,
    int scheduleVersion,
    LocalDate dueDate,
    BigDecimal expected,
    BigDecimal waived,
    BigDecimal allocated,
    BigDecimal remaining,
    String status,
    boolean advance,
    LocalDate clearedOn,
    String adjustmentReason) {}
