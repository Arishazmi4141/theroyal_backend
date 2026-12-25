package com.theroyal.security;

/** The access token is missing, malformed, wrongly signed or expired. */
public class InvalidTokenException extends RuntimeException {

  private static final long serialVersionUID = 1L;

  private final boolean expired;

  public InvalidTokenException(boolean expired) {
    super(expired ? "Access token expired" : "Access token invalid");
    this.expired = expired;
  }

  public boolean expired() {
    return expired;
  }
}
