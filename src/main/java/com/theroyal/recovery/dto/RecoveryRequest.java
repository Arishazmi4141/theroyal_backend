package com.theroyal.recovery.dto;

import com.theroyal.collection.entity.PaymentMethod;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * POST /loans/{loanNumber}/recoveries: money received on a written-off loan. {@code recoveryDate}
 * defaults to today; an earlier date (not before the write-off) needs {@code backdateReason}.
 * Warnings the request raises must be acknowledged.
 */
public record RecoveryRequest(
    @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
    @NotNull PaymentMethod method,
    @Size(max = 60) String referenceNo,
    @Size(max = 500) String notes,
    LocalDate recoveryDate,
    @Size(max = 300) String backdateReason,
    List<@Size(max = 40) String> acknowledgedWarnings) {}
