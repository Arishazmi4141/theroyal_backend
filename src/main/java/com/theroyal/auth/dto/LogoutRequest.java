package com.theroyal.auth.dto;

import jakarta.validation.constraints.Size;

/** The refresh token to revoke; optional (the access token alone identifies the user). */
public record LogoutRequest(@Size(max = 100) String refreshToken) {

  @Override
  public String toString() {
    return "LogoutRequest[refreshToken=***]";
  }
}
