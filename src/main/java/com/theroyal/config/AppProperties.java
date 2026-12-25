package com.theroyal.config;

import jakarta.validation.constraints.NotNull;
import java.time.ZoneId;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.validation.annotation.Validated;

/** Typed {@code app.*} settings from application.yml. */
@Validated
@ConfigurationProperties(prefix = "app")
public record AppProperties(@NotNull ZoneId businessZone, Cors cors) {

  public AppProperties {
    cors = cors == null ? new Cors(List.of()) : cors;
  }

  /** Allowed CORS origins: only the Next.js server (BFF). */
  public record Cors(List<String> allowedOrigins) {
    public Cors {
      allowedOrigins =
          allowedOrigins == null
              ? List.of()
              : allowedOrigins.stream().map(String::trim).filter(s -> !s.isEmpty()).toList();
    }
  }
}
