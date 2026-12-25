package com.theroyal.security;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

/**
 * Verified contents of an access token (docs/08 §2.3).
 *
 * @param subject user public id
 * @param tokenVersion must equal the user's current {@code token_version}
 */
public record AccessTokenClaims(
    UUID subject,
    String role,
    Set<String> permissions,
    int tokenVersion,
    boolean passwordChangeRequired,
    Instant expiresAt) {

  public AccessTokenClaims {
    permissions = Set.copyOf(permissions);
  }
}
