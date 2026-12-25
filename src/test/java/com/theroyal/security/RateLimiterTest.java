package com.theroyal.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import org.junit.jupiter.api.Test;

class RateLimiterTest {

  final RateLimiter limiter = new RateLimiter();

  @Test
  void allowsTheLimitThenAnswers429WithRetryAfter() {
    for (int i = 0; i < 5; i++) {
      limiter.consume("login:ip-user:1.2.3.4|ravi", 5);
    }
    assertThatThrownBy(() -> limiter.consume("login:ip-user:1.2.3.4|ravi", 5))
        .isInstanceOfSatisfying(
            RateLimitedException.class,
            e -> {
              assertThat(e.code()).isEqualTo("RATE_LIMITED");
              assertThat(e.status().value()).isEqualTo(429);
              assertThat(e.retryAfterSeconds()).isBetween(1L, 61L);
            });
  }

  @Test
  void keysAreIndependent() {
    for (int i = 0; i < 5; i++) {
      limiter.consume("a", 5);
    }
    limiter.consume("b", 5);
  }
}
