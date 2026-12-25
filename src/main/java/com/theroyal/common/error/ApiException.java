package com.theroyal.common.error;

import org.springframework.http.HttpStatus;

/**
 * Base class for expected, client-facing failures. The {@code code} is stable and documented; the
 * message is safe to show to users (no internal details).
 */
public abstract class ApiException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final HttpStatus status;
  private final String code;

  protected ApiException(HttpStatus status, String code, String message) {
    super(message);
    this.status = status;
    this.code = code;
  }

  public HttpStatus status() {
    return status;
  }

  public String code() {
    return code;
  }
}
