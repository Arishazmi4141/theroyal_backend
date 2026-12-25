package com.theroyal.loan.settlement;

import com.theroyal.collection.entity.PaymentMethod;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;

/**
 * POST /loans/{loanNumber}/settle: the amount accepted in settlement (≤ total outstanding), how it
 * was paid, and why the loan is being settled. With {@code close = true} the loan is also closed in
 * the same step, which requires the amount to cover the principal still owed.
 */
public record SettleRequest(
    @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
    @NotNull PaymentMethod method,
    @Size(max = 60) String referenceNo,
    @Size(max = 500) String notes,
    @NotBlank @Size(min = 5, max = 300) String reason,
    Boolean close) {

  public boolean closeAfter() {
    return Boolean.TRUE.equals(close);
  }
}
