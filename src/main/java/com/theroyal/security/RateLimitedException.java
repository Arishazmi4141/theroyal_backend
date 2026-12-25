package com.theroyal.security;

import com.theroyal.common.error.ApiException;
import org.springframework.http.HttpStatus;

/** HTTP 429 with {@code Retry-After}. */
public class RateLimitedException extends ApiException {

  private static final long serialVersionUID = 1L;

  private final long retryAfterSeconds;

  public RateLimitedException(long retryAfterSeconds) {
    super(
        HttpStatus.TOO_MANY_REQUESTS,
        "RATE_LIMITED",
        "Too many attempts. Please wait a moment and try again.");
    this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
  }

  public long retryAfterSeconds() {
    return retryAfterSeconds;
  }
}
