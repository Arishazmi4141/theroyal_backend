package com.theroyal.security;

import java.security.Principal;
import java.util.Set;
import java.util.UUID;

/**
 * The signed-in user, built from a verified access token plus the server-side session check.
 * Services receive it (or its {@code userId}) from controllers; nothing here comes from request
 * parameters.
 *
 * @param userId internal id (never exposed in the API)
 * @param publicId public id, the token subject
 * @param role role code, e.g. {@code ADMIN}
 * @param permissions permission codes (authorities)
 * @param passwordChangeRequired only change-password, me and logout are allowed while true
 */
public record AuthenticatedUser(
    long userId,
    UUID publicId,
    String role,
    Set<String> permissions,
    boolean passwordChangeRequired)
    implements Principal {

  public AuthenticatedUser {
    permissions = Set.copyOf(permissions);
  }

  @Override
  public String getName() {
    return publicId.toString();
  }

  public boolean has(String permission) {
    return permissions.contains(permission);
  }
}
