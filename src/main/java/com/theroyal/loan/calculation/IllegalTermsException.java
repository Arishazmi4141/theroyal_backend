package com.theroyal.loan.calculation;

/**
 * Loan terms that cannot produce a valid contract, e.g. a total payable below the principal. The
 * service layer turns it into a 400 with {@link #field()} so the wizard can show it next to the
 * input.
 */
public class IllegalTermsException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final String field;
  private final String code;

  public IllegalTermsException(String field, String code, String message) {
    super(message);
    this.field = field;
    this.code = code;
  }

  /** The request field the problem belongs to (API field name). */
  public String field() {
    return field;
  }

  /** Stable UPPER_SNAKE code, e.g. {@code TOTAL_BELOW_PRINCIPAL}. */
  public String code() {
    return code;
  }
}
