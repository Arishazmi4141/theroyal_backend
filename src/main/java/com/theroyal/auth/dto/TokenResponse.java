package com.theroyal.auth.dto;

import java.time.Instant;

/**
 * Tokens for the BFF, which stores them in httpOnly cookies (D-07). The browser never sees them.
 */
public record TokenResponse(
    String accessToken,
    Instant accessTokenExpiresAt,
    String refreshToken,
    Instant refreshTokenExpiresAt,
    CurrentUserResponse user) {

  @Override
  public String toString() {
    return "TokenResponse[tokens=***, user=" + user + "]";
  }
}
