package com.theroyal.security;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Typed {@code app.security.*} settings (application.yml; secrets from env vars only). */
@Validated
@ConfigurationProperties(prefix = "app.security")
public record SecurityProperties(
    @Valid @NotNull Jwt jwt,
    @Valid @NotNull Lockout lockout,
    @Valid @NotNull RateLimit rateLimit,
    boolean trustForwardedFor) {

  /**
   * @param secret base64 of at least 32 random bytes (HS256 key)
   */
  public record Jwt(
      @NotBlank String secret,
      @Min(1) @Max(60) int accessTtlMinutes,
      @Min(1) @Max(30) int refreshTtlDays) {

    @Override
    public String toString() {
      // Never print the secret (e.g. in a bind-failure message or a debugger).
      return "Jwt[secret=***, accessTtlMinutes="
          + accessTtlMinutes
          + ", refreshTtlDays="
          + refreshTtlDays
          + "]";
    }
  }

  public record Lockout(@Min(1) int maxAttempts, @NotNull Duration duration) {}

  /** Requests per minute. */
  public record RateLimit(
      @Min(1) int loginPerIpAndUsername,
      @Min(1) int loginPerIp,
      @Min(1) int refreshPerUser,
      @Min(1) int passwordChangePerUser) {}
}
