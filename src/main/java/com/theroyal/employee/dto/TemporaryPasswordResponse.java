package com.theroyal.employee.dto;

/** Shown once after an admin reset; never stored or logged. */
public record TemporaryPasswordResponse(String username, String temporaryPassword) {

  @Override
  public String toString() {
    return "TemporaryPasswordResponse[username=" + username + ", temporaryPassword=***]";
  }
}
