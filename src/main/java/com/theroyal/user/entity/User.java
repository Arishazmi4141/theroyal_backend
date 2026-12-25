package com.theroyal.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Duration;
import java.time.Instant;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

/**
 * A login (admin or employee). State changes go through the methods below so the security rules
 * (lock-out, token version, password-change flag) stay in one place.
 */
@Entity
@Table(name = "users")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class User {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "public_id", nullable = false, unique = true, updatable = false)
  private UUID publicId;

  @Column(nullable = false, unique = true, length = 40)
  private String username;

  @Column(name = "password_hash", nullable = false, length = 100)
  private String passwordHash;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "role_id", nullable = false)
  private Role role;

  @Column(name = "full_name", nullable = false, length = 120)
  private String fullName;

  @Column(length = 15)
  private String mobile;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 30)
  private UserStatus status;

  @Column(name = "must_change_password", nullable = false)
  private boolean mustChangePassword;

  @Column(name = "failed_login_count", nullable = false)
  private int failedLoginCount;

  @Column(name = "locked_until")
  private Instant lockedUntil;

  @Column(name = "password_changed_at")
  private Instant passwordChangedAt;

  @Column(name = "last_login_at")
  private Instant lastLoginAt;

  @Column(name = "token_version", nullable = false)
  private int tokenVersion;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "created_by", updatable = false)
  private Long createdBy;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "updated_by")
  private Long updatedBy;

  @Version
  @Column(nullable = false)
  private long version;

  /**
   * A new login. The username must already be normalised (lower-case) and the password hashed.
   *
   * @param mustChangePassword true for temporary passwords (always, today)
   */
  public static User create(
      String username,
      String passwordHash,
      Role role,
      String fullName,
      String mobile,
      boolean mustChangePassword,
      Long createdBy) {
    User user = new User();
    user.publicId = UUID.randomUUID();
    user.username = Objects.requireNonNull(username);
    user.passwordHash = Objects.requireNonNull(passwordHash);
    user.role = Objects.requireNonNull(role);
    user.fullName = Objects.requireNonNull(fullName).strip();
    user.mobile = mobile;
    user.status = UserStatus.ACTIVE;
    user.mustChangePassword = mustChangePassword;
    user.createdBy = createdBy;
    user.updatedBy = createdBy;
    return user;
  }

  public boolean isActive() {
    return status == UserStatus.ACTIVE;
  }

  public boolean isLockedAt(Instant now) {
    return lockedUntil != null && lockedUntil.isAfter(now);
  }

  /**
   * Counts a wrong password. Reaching {@code maxAttempts} locks the login for {@code lockFor} and
   * restarts the count.
   *
   * @return true if this failure locked the login
   */
  public boolean registerFailedLogin(Instant now, int maxAttempts, Duration lockFor) {
    failedLoginCount++;
    if (failedLoginCount >= maxAttempts) {
      failedLoginCount = 0;
      lockedUntil = now.plus(lockFor);
      return true;
    }
    return false;
  }

  public void registerSuccessfulLogin(Instant now) {
    failedLoginCount = 0;
    lockedUntil = null;
    lastLoginAt = now;
  }

  /** Re-hash with the current encoder settings (e.g. a higher BCrypt cost), same password. */
  public void upgradePasswordHash(String newHash) {
    passwordHash = Objects.requireNonNull(newHash);
  }

  /** The user chose a new password: clears the change-required flag and ends all other sessions. */
  public void changePassword(String newHash, Instant now) {
    passwordHash = Objects.requireNonNull(newHash);
    mustChangePassword = false;
    passwordChangedAt = now;
    tokenVersion++;
    updatedBy = id;
  }

  /** Ends every session: access tokens stop working at their next request. */
  public void invalidateSessions(Long actorId) {
    tokenVersion++;
    updatedBy = actorId;
  }

  /** Administrative deactivation: sign-in refused, current sessions end. */
  public void deactivate(Long actorId) {
    status = UserStatus.INACTIVE;
    tokenVersion++;
    updatedBy = actorId;
  }

  public void activate(Long actorId) {
    status = UserStatus.ACTIVE;
    failedLoginCount = 0;
    lockedUntil = null;
    updatedBy = actorId;
  }

  /** Admin reset: a temporary password that must be changed; unlocks; ends sessions. */
  public void setTemporaryPassword(String hash, Long actorId) {
    passwordHash = Objects.requireNonNull(hash);
    mustChangePassword = true;
    failedLoginCount = 0;
    lockedUntil = null;
    tokenVersion++;
    updatedBy = actorId;
  }

  /** The user set a new password through a one-time reset link: unlocks; ends sessions. */
  public void resetPasswordByLink(String hash, Instant now) {
    passwordHash = Objects.requireNonNull(hash);
    mustChangePassword = false;
    passwordChangedAt = now;
    failedLoginCount = 0;
    lockedUntil = null;
    tokenVersion++;
    updatedBy = id;
  }

  public void updateProfile(String fullName, String mobile, Long actorId) {
    this.fullName = Objects.requireNonNull(fullName);
    this.mobile = mobile;
    updatedBy = actorId;
  }
}
