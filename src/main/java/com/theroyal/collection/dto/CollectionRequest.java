package com.theroyal.collection.dto;

import com.theroyal.collection.entity.PaymentMethod;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * POST /collections (docs/07 §2.6). {@code paymentDate} defaults to today; an earlier date needs
 * {@code backdateReason} and is admin only unless the collection policy allows it (Q-30).
 */
public record CollectionRequest(
    @NotBlank @Size(max = 20) String loanNumber,
    @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
    @NotNull PaymentMethod method,
    @Size(max = 60) String referenceNo,
    @Size(max = 500) String notes,
    LocalDate paymentDate,
    @Size(max = 300) String backdateReason) {}
