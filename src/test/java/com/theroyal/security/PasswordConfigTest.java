package com.theroyal.security;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.security.crypto.password.PasswordEncoder;

class PasswordConfigTest {

  private final PasswordEncoder encoder = new PasswordConfig().passwordEncoder();

  @Test
  void hashesWithBcryptStrength12AndPrefix() {
    String hash = encoder.encode("Royal2026");
    assertThat(hash).startsWith("{bcrypt}$2a$12$").doesNotContain("Royal2026");
    assertThat(encoder.matches("Royal2026", hash)).isTrue();
    assertThat(encoder.matches("royal2026", hash)).isFalse();
  }

  @Test
  void sameInputGivesDifferentHashes() {
    assertThat(encoder.encode("Royal2026")).isNotEqualTo(encoder.encode("Royal2026"));
  }
}
