package com.theroyal.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.ExpiredJwtException;
import io.jsonwebtoken.JwtException;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Collection;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import javax.crypto.SecretKey;
import org.springframework.stereotype.Service;

/**
 * Issues and verifies HS256 access tokens (docs/08 §2.3). The key comes from {@code JWT_SECRET}
 * (base64, at least 256 bits); a weaker or malformed key stops the application at startup.
 */
@Service
public class JwtService {

  static final String ISSUER = "theroyal";
  private static final int MIN_KEY_BYTES = 32;
  private static final long CLOCK_SKEW_SECONDS = 30;

  private final SecretKey key;
  private final Duration accessTtl;
  private final Clock clock;

  public JwtService(SecurityProperties properties, Clock clock) {
    this.key = decodeKey(properties.jwt().secret());
    this.accessTtl = Duration.ofMinutes(properties.jwt().accessTtlMinutes());
    this.clock = clock;
  }

  public Duration accessTtl() {
    return accessTtl;
  }

  public IssuedToken issue(
      UUID subject,
      String role,
      Collection<String> permissions,
      int tokenVersion,
      boolean passwordChangeRequired) {
    Instant now = clock.instant();
    Instant expiresAt = now.plus(accessTtl);
    String token =
        Jwts.builder()
            .issuer(ISSUER)
            .subject(subject.toString())
            .id(UUID.randomUUID().toString())
            .issuedAt(Date.from(now))
            .expiration(Date.from(expiresAt))
            .claim("role", role)
            .claim("perms", permissions.stream().sorted().toList())
            .claim("tv", tokenVersion)
            .claim("pcr", passwordChangeRequired)
            .signWith(key, Jwts.SIG.HS256)
            .compact();
    return new IssuedToken(token, expiresAt);
  }

  /**
   * Verifies signature, issuer and expiry, then reads the claims.
   *
   * @throws InvalidTokenException when anything is wrong
   */
  public AccessTokenClaims verify(String token) {
    Claims claims;
    try {
      claims =
          Jwts.parser()
              .verifyWith(key)
              .requireIssuer(ISSUER)
              .clock(() -> Date.from(clock.instant()))
              .clockSkewSeconds(CLOCK_SKEW_SECONDS)
              .build()
              .parseSignedClaims(token)
              .getPayload();
    } catch (ExpiredJwtException e) {
      throw new InvalidTokenException(true);
    } catch (JwtException | IllegalArgumentException e) {
      throw new InvalidTokenException(false);
    }
    try {
      UUID subject = UUID.fromString(claims.getSubject());
      String role = claims.get("role", String.class);
      Number tokenVersion = claims.get("tv", Number.class);
      Boolean pcr = claims.get("pcr", Boolean.class);
      Object perms = claims.get("perms");
      if (role == null
          || tokenVersion == null
          || pcr == null
          || !(perms instanceof Collection<?>)) {
        throw new InvalidTokenException(false);
      }
      Set<String> permissions = new LinkedHashSet<>();
      for (Object p : (Collection<?>) perms) {
        if (!(p instanceof String s)) {
          throw new InvalidTokenException(false);
        }
        permissions.add(s);
      }
      return new AccessTokenClaims(
          subject,
          role,
          permissions,
          tokenVersion.intValue(),
          pcr,
          claims.getExpiration().toInstant());
    } catch (IllegalArgumentException | NullPointerException | ClassCastException e) {
      throw new InvalidTokenException(false);
    }
  }

  private static SecretKey decodeKey(String secret) {
    if (secret == null || secret.isBlank() || secret.startsWith("${")) {
      throw new IllegalStateException(
          "JWT_SECRET is not set: give it base64 of at least 32 random bytes"
              + " (openssl rand -base64 48)");
    }
    byte[] bytes;
    try {
      bytes = Base64.getDecoder().decode(secret.strip());
    } catch (IllegalArgumentException e) {
      throw new IllegalStateException("JWT_SECRET must be base64 (openssl rand -base64 48)");
    }
    if (bytes.length < MIN_KEY_BYTES) {
      throw new IllegalStateException(
          "JWT_SECRET must decode to at least " + MIN_KEY_BYTES + " bytes");
    }
    return Keys.hmacShaKeyFor(bytes);
  }
}
