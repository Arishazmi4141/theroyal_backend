package com.theroyal.security;

/** Where a request came from, for audit and rate limits. Both values are already sanitised. */
public record ClientInfo(String ip, String userAgent) {

  public static final ClientInfo SYSTEM = new ClientInfo(null, "system");
}
