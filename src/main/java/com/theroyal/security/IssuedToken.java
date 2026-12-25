package com.theroyal.security;

import java.time.Instant;

/** A token string and its expiry. */
public record IssuedToken(String value, Instant expiresAt) {

  @Override
  public String toString() {
    return "IssuedToken[value=***, expiresAt=" + expiresAt + "]";
  }
}
