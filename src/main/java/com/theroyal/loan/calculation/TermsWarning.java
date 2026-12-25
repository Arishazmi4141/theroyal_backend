package com.theroyal.loan.calculation;

/** Terms that are allowed but need the admin's explicit confirmation (spec §4.1). */
public enum TermsWarning {
  /** Total payable equals the principal: the loan earns nothing. */
  ZERO_INTEREST,
  /** The regular installment is not a whole rupee [PROVISIONAL Q-32: warn only]. */
  INSTALLMENT_HAS_PAISE
}
