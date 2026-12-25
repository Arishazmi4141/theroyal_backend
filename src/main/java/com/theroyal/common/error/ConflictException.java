package com.theroyal.common.error;

import org.springframework.http.HttpStatus;

/** Version conflict, duplicate, or idempotency-key mismatch → HTTP 409. */
public class ConflictException extends ApiException {

  private static final long serialVersionUID = 1L;

  public ConflictException(String code, String message) {
    super(HttpStatus.CONFLICT, code, message);
  }
}
