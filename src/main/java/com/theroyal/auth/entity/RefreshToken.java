package com.theroyal.auth.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** A refresh token (hash only). One family per sign-in; each use rotates it within the family. */
@Entity
@Table(name = "refresh_tokens")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class RefreshToken {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "user_id", nullable = false, updatable = false)
  private Long userId;

  @Column(name = "token_hash", nullable = false, unique = true, length = 64, updatable = false)
  private String tokenHash;

  @Column(name = "family_id", nullable = false, updatable = false)
  private UUID familyId;

  @Column(name = "expires_at", nullable = false, updatable = false)
  private Instant expiresAt;

  @Column(name = "revoked_at")
  private Instant revokedAt;

  @Enumerated(EnumType.STRING)
  @Column(name = "revoke_reason", length = 30)
  private RefreshTokenRevokeReason revokeReason;

  @Column(name = "replaced_by_id")
  private Long replacedById;

  @Column(name = "created_ip", length = 45, updatable = false)
  private String createdIp;

  @Column(name = "user_agent", length = 300, updatable = false)
  private String userAgent;

  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  public RefreshToken(
      Long userId,
      String tokenHash,
      UUID familyId,
      Instant createdAt,
      Instant expiresAt,
      String createdIp,
      String userAgent) {
    this.userId = userId;
    this.tokenHash = tokenHash;
    this.familyId = familyId;
    this.createdAt = createdAt;
    this.expiresAt = expiresAt;
    this.createdIp = createdIp;
    this.userAgent = userAgent;
  }

  public boolean isRevoked() {
    return revokedAt != null;
  }

  public boolean isExpiredAt(Instant now) {
    return !expiresAt.isAfter(now);
  }

  public void revoke(Instant now, RefreshTokenRevokeReason reason) {
    if (revokedAt == null) {
      revokedAt = now;
      revokeReason = reason;
    }
  }

  public void rotateTo(RefreshToken successor, Instant now) {
    revoke(now, RefreshTokenRevokeReason.ROTATED);
    replacedById = successor.getId();
  }
}
