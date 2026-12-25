package com.theroyal.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

class ClientInfoResolverTest {

  static ClientInfoResolver resolver(boolean trust) {
    return new ClientInfoResolver(
        new SecurityProperties(
            new SecurityProperties.Jwt("x", 15, 7),
            new SecurityProperties.Lockout(5, Duration.ofMinutes(15)),
            new SecurityProperties.RateLimit(5, 20, 30, 5),
            trust));
  }

  static MockHttpServletRequest request() {
    MockHttpServletRequest request = new MockHttpServletRequest();
    request.setRemoteAddr("10.0.0.5");
    request.addHeader("X-Forwarded-For", "203.0.113.9, 10.0.0.1");
    return request;
  }

  @Test
  void forwardedForIsIgnoredUnlessTrusted() {
    assertThat(resolver(false).resolve(request()).ip()).isEqualTo("10.0.0.5");
    assertThat(resolver(true).resolve(request()).ip()).isEqualTo("203.0.113.9");
  }

  @Test
  void spoofedGarbageIsDropped() {
    MockHttpServletRequest request = request();
    request.removeHeader("X-Forwarded-For");
    request.addHeader("X-Forwarded-For", "<script>");
    assertThat(resolver(true).resolve(request).ip()).isNull();
  }

  @Test
  void userAgentIsCleanedAndTruncated() {
    MockHttpServletRequest request = request();
    request.addHeader("User-Agent", "Mozilla\r\nX: y" + "z".repeat(400));
    String userAgent = resolver(false).resolve(request).userAgent();
    assertThat(userAgent).hasSize(300).doesNotContain("\r").doesNotContain("\n");
  }
}
