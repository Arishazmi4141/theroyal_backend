package com.theroyal.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** The token from a reset link. Sent in a body, never a URL query, so it stays out of logs. */
public record ResetTokenRequest(@NotBlank @Size(max = 100) String token) {

  @Override
  public String toString() {
    return "ResetTokenRequest[token=***]";
  }
}
