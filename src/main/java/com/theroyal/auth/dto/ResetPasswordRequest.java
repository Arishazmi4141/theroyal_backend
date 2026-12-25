package com.theroyal.auth.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record ResetPasswordRequest(
    @NotBlank @Size(max = 100) String token, @NotBlank @Size(max = 200) String newPassword) {

  @Override
  public String toString() {
    return "ResetPasswordRequest[***]";
  }
}
