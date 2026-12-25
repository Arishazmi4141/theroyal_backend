package com.theroyal;

import java.util.TimeZone;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.autoconfigure.security.servlet.UserDetailsServiceAutoConfiguration;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;

/**
 * THE ROYAL — loan management and daily collection ERP.
 *
 * <p>{@link UserDetailsServiceAutoConfiguration} is excluded so Spring Boot never generates (and
 * logs) a default password. Real authentication arrives in Phase 6.
 */
@SpringBootApplication(exclude = UserDetailsServiceAutoConfiguration.class)
@ConfigurationPropertiesScan
public class TheRoyalApplication {

  public static void main(String[] args) {
    // JVM works in UTC; business dates are converted explicitly with the Asia/Kolkata Clock.
    TimeZone.setDefault(TimeZone.getTimeZone("UTC"));
    SpringApplication.run(TheRoyalApplication.class, args);
  }
}
