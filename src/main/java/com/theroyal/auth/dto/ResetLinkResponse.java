package com.theroyal.auth.dto;

import java.time.Instant;

/**
 * A one-time reset token, shown once to the admin, who shares the link {@code
 * /reset-password?token=…} with the employee. Only its hash is stored.
 */
public record ResetLinkResponse(String token, Instant expiresAt) {

  @Override
  public String toString() {
    return "ResetLinkResponse[token=***, expiresAt=" + expiresAt + "]";
  }
}
