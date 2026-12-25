package com.theroyal.common.error;

import org.springframework.http.HttpStatus;

/** A valid request that breaks a business rule, e.g. {@code LOAN_NOT_ACTIVE} → HTTP 422. */
public class BusinessRuleException extends ApiException {

  private static final long serialVersionUID = 1L;

  public BusinessRuleException(String code, String message) {
    super(HttpStatus.UNPROCESSABLE_ENTITY, code, message);
  }
}
