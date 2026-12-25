package com.theroyal.collection.dto;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;

/** POST /collections/preview (docs/07 §2.14): read-only, nothing is saved. */
public record CollectionPreviewRequest(
    @NotBlank @Size(max = 20) String loanNumber,
    @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
    LocalDate paymentDate) {}
