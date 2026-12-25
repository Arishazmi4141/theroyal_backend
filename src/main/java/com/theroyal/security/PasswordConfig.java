package com.theroyal.security;

import java.util.Map;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.DelegatingPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;

/**
 * Password hashing (CLAUDE.md §13): BCrypt, strength 12, behind a {@link DelegatingPasswordEncoder}
 * so stored hashes carry an {@code {bcrypt}} prefix and the algorithm can be upgraded later.
 */
@Configuration(proxyBeanMethods = false)
public class PasswordConfig {

  static final int BCRYPT_STRENGTH = 12;

  @Bean
  PasswordEncoder passwordEncoder() {
    return new DelegatingPasswordEncoder(
        "bcrypt", Map.of("bcrypt", new BCryptPasswordEncoder(BCRYPT_STRENGTH)));
  }
}
