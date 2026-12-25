package com.theroyal.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theroyal.support.MutableClock;
import com.theroyal.support.TestSecrets;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.Base64;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class JwtServiceTest {

  static final ZoneId IST = ZoneId.of("Asia/Kolkata");
  final MutableClock clock = new MutableClock(Instant.parse("2026-12-07T04:30:00Z"), IST);

  static SecurityProperties props(String secret) {
    return new SecurityProperties(
        new SecurityProperties.Jwt(secret, 15, 7),
        new SecurityProperties.Lockout(5, Duration.ofMinutes(15)),
        new SecurityProperties.RateLimit(5, 20, 30, 5),
        false);
  }

  final JwtService jwt = new JwtService(props(TestSecrets.jwtSecret()), clock);
  final UUID subject = UUID.randomUUID();

  @Test
  void roundTripKeepsEveryClaim() {
    IssuedToken token = jwt.issue(subject, "EMPLOYEE", List.of("B", "A"), 3, true);

    AccessTokenClaims claims = jwt.verify(token.value());

    assertThat(claims.subject()).isEqualTo(subject);
    assertThat(claims.role()).isEqualTo("EMPLOYEE");
    assertThat(claims.permissions()).isEqualTo(Set.of("A", "B"));
    assertThat(claims.tokenVersion()).isEqualTo(3);
    assertThat(claims.passwordChangeRequired()).isTrue();
    assertThat(token.expiresAt()).isEqualTo(clock.instant().plus(Duration.ofMinutes(15)));
    assertThat(token.toString()).doesNotContain(token.value());
  }

  @Test
  void expiredTokenIsReportedAsExpired() {
    IssuedToken token = jwt.issue(subject, "ADMIN", List.of(), 0, false);
    clock.advance(Duration.ofMinutes(16));

    assertThatThrownBy(() -> jwt.verify(token.value()))
        .isInstanceOfSatisfying(InvalidTokenException.class, e -> assertThat(e.expired()).isTrue());
  }

  @Test
  void smallClockSkewIsTolerated() {
    IssuedToken token = jwt.issue(subject, "ADMIN", List.of(), 0, false);
    clock.advance(Duration.ofMinutes(15).plusSeconds(20));
    assertThat(jwt.verify(token.value()).subject()).isEqualTo(subject);
  }

  @Test
  void tokenSignedWithAnotherKeyIsRejected() {
    JwtService other = new JwtService(props(TestSecrets.random(48)), clock);
    IssuedToken token = other.issue(subject, "ADMIN", List.of("X"), 0, false);

    assertThatThrownBy(() -> jwt.verify(token.value()))
        .isInstanceOfSatisfying(
            InvalidTokenException.class, e -> assertThat(e.expired()).isFalse());
  }

  @Test
  void modifiedPayloadIsRejected() {
    String[] parts =
        jwt.issue(subject, "EMPLOYEE", List.of("AUTH_SELF"), 0, false).value().split("\\.");
    String payload =
        new String(Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8)
            .replace("EMPLOYEE", "ADMIN");
    String forged =
        parts[0]
            + "."
            + Base64.getUrlEncoder()
                .withoutPadding()
                .encodeToString(payload.getBytes(StandardCharsets.UTF_8))
            + "."
            + parts[2];

    assertThatThrownBy(() -> jwt.verify(forged)).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void unsignedTokenIsRejected() {
    String header =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString("{\"alg\":\"none\"}".getBytes(StandardCharsets.UTF_8));
    String payload =
        Base64.getUrlEncoder()
            .withoutPadding()
            .encodeToString(
                ("{\"iss\":\"theroyal\",\"sub\":\""
                        + subject
                        + "\",\"role\":\"ADMIN\",\"perms\":[],\"tv\":0,\"pcr\":false,\"exp\":4102444800}")
                    .getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> jwt.verify(header + "." + payload + "."))
        .isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void garbageIsRejected() {
    assertThatThrownBy(() -> jwt.verify("")).isInstanceOf(InvalidTokenException.class);
    assertThatThrownBy(() -> jwt.verify("a.b.c")).isInstanceOf(InvalidTokenException.class);
  }

  @Test
  void weakOrMalformedSecretStopsStartupWithoutEchoingIt() {
    String weak = Base64.getEncoder().encodeToString(new byte[16]);
    assertThatThrownBy(() -> new JwtService(props(weak), clock))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("at least 32 bytes")
        .hasMessageNotContaining(weak);
    assertThatThrownBy(() -> new JwtService(props("not base64 !!"), clock))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageNotContaining("not base64 !!");
  }

  @Test
  void missingSecretSaysSo() {
    // An unset env var reaches the binder as the literal placeholder text.
    assertThatThrownBy(() -> new JwtService(props("${JWT_SECRET}"), clock))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageStartingWith("JWT_SECRET is not set");
  }

  @Test
  void propertiesNeverPrintTheSecret() {
    String secret = TestSecrets.jwtSecret();
    assertThat(props(secret).toString()).doesNotContain(secret);
  }
}
