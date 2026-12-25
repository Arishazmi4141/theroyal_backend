package com.theroyal.topup.dto;

import com.theroyal.loan.entity.DisbursementMethod;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * The terms an admin decides for a top-up (preview and approve, A-21). Everything is optional
 * except the disbursement method on approval: the amount defaults to the requested amount, the
 * interest to the amount × the product's flat rate (or the loan's own interest percentage), the
 * installment to the loan's current one and the effective date to today (spec §8).
 */
public record TopupTermsRequest(
    @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
    @DecimalMin("0.00") @Digits(integer = 12, fraction = 2) BigDecimal interestAmount,
    @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal installmentAmount,
    LocalDate effectiveDate,
    DisbursementMethod disbursementMethod,
    @Size(max = 300) String note,
    @Size(max = 10) List<String> acknowledgedWarnings) {

  public static TopupTermsRequest empty() {
    return new TopupTermsRequest(null, null, null, null, null, null, null);
  }
}
