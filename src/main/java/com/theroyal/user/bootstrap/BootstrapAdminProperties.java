package com.theroyal.user.bootstrap;

import org.springframework.boot.context.properties.ConfigurationProperties;

/** {@code app.bootstrap-admin.*}: the first administrator (from env vars, first start only). */
@ConfigurationProperties(prefix = "app.bootstrap-admin")
public record BootstrapAdminProperties(String username, String password, String fullName) {

  public boolean isConfigured() {
    return username != null && !username.isBlank() && password != null && !password.isBlank();
  }

  @Override
  public String toString() {
    return "BootstrapAdminProperties[username=" + username + ", password=***]";
  }
}
