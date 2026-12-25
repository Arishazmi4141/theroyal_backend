package com.theroyal.loan.reschedule;

import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * POST /loans/{loanNumber}/reschedule[/preview] (spec §9, A-10). Everything is optional for the
 * preview: the installment defaults to the loan's current one, the effective date to today and
 * {@code foldArrears} to false. The reschedule itself needs a reason (5–300 characters) and every
 * warning of the preview acknowledged.
 */
public record RescheduleRequest(
    @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal installmentAmount,
    LocalDate effectiveDate,
    Boolean foldArrears,
    @Size(max = 300) String reason,
    @Size(max = 10) List<String> acknowledgedWarnings) {

  public static RescheduleRequest empty() {
    return new RescheduleRequest(null, null, null, null, null);
  }

  public boolean fold() {
    return Boolean.TRUE.equals(foldArrears);
  }
}
