package com.theroyal.auth.service;

import com.theroyal.common.error.ApiException;
import org.springframework.http.HttpStatus;

/**
 * Sign-in or token refresh failed (HTTP 401). Transactions do NOT roll back on it: the
 * failed-attempt counter, lock-out and token revocations must be saved even though the request
 * fails.
 */
public class AuthenticationFailedException extends ApiException {

  private static final long serialVersionUID = 1L;

  private AuthenticationFailedException(String code, String message) {
    super(HttpStatus.UNAUTHORIZED, code, message);
  }

  /** Same message for unknown user, wrong password and inactive account (no enumeration). */
  public static AuthenticationFailedException invalidCredentials() {
    return new AuthenticationFailedException("INVALID_CREDENTIALS", "Invalid username or password");
  }

  /** Only after the correct password was given for a locked account (docs/08 §2.1). */
  public static AuthenticationFailedException accountLocked(long minutes) {
    return new AuthenticationFailedException(
        "ACCOUNT_LOCKED",
        "Too many failed attempts. Try again in "
            + minutes
            + (minutes == 1 ? " minute." : " minutes."));
  }

  public static AuthenticationFailedException invalidRefreshToken() {
    return new AuthenticationFailedException(
        "INVALID_REFRESH_TOKEN", "Your session has ended. Please sign in again.");
  }
}
