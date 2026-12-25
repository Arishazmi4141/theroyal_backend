package com.theroyal.auth.service;

import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.auth.dto.CurrentUserResponse;
import com.theroyal.auth.dto.TokenResponse;
import com.theroyal.auth.entity.LoginAttempt;
import com.theroyal.auth.entity.RefreshToken;
import com.theroyal.auth.entity.RefreshTokenRevokeReason;
import com.theroyal.auth.password.PasswordPolicy;
import com.theroyal.auth.repository.LoginAttemptRepository;
import com.theroyal.auth.repository.RefreshTokenRepository;
import com.theroyal.common.api.ApiErrorResponse.FieldDetail;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.security.IssuedToken;
import com.theroyal.security.JwtService;
import com.theroyal.security.RateLimiter;
import com.theroyal.security.SecurityProperties;
import com.theroyal.security.SessionValidator;
import com.theroyal.user.Usernames;
import com.theroyal.user.entity.User;
import com.theroyal.user.repository.RoleRepository;
import com.theroyal.user.repository.UserRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Sign-in, token refresh with rotation and reuse detection, sign-out and password change (docs/08
 * §2). All failures answer with the same generic message so usernames cannot be probed.
 */
@Service
public class AuthService {

  private static final Logger log = LoggerFactory.getLogger(AuthService.class);
  private static final int MAX_LOGGED_USERNAME = 40;
  private static final String ENTITY_USER = "USER";

  private final UserRepository users;
  private final RoleRepository roles;
  private final RefreshTokenRepository refreshTokens;
  private final LoginAttemptRepository loginAttempts;
  private final PasswordEncoder passwordEncoder;
  private final PasswordPolicy passwordPolicy;
  private final JwtService jwtService;
  private final SessionValidator sessionValidator;
  private final RateLimiter rateLimiter;
  private final AuditService audit;
  private final SecurityProperties properties;
  private final Clock clock;

  /** Hash checked when the username does not exist, so the response time does not reveal it. */
  private volatile String dummyHash;

  public AuthService(
      UserRepository users,
      RoleRepository roles,
      RefreshTokenRepository refreshTokens,
      LoginAttemptRepository loginAttempts,
      PasswordEncoder passwordEncoder,
      PasswordPolicy passwordPolicy,
      JwtService jwtService,
      SessionValidator sessionValidator,
      RateLimiter rateLimiter,
      AuditService audit,
      SecurityProperties properties,
      Clock clock) {
    this.users = users;
    this.roles = roles;
    this.refreshTokens = refreshTokens;
    this.loginAttempts = loginAttempts;
    this.passwordEncoder = passwordEncoder;
    this.passwordPolicy = passwordPolicy;
    this.jwtService = jwtService;
    this.sessionValidator = sessionValidator;
    this.rateLimiter = rateLimiter;
    this.audit = audit;
    this.properties = properties;
    this.clock = clock;
  }

  // ---------------------------------------------------------------- sign-in

  @Transactional(noRollbackFor = AuthenticationFailedException.class)
  public TokenResponse login(String rawUsername, String password, ClientInfo client) {
    String username = Usernames.normalize(rawUsername);
    String ipKey = client.ip() == null ? "unknown" : client.ip();
    rateLimiter.consume("login:ip:" + ipKey, properties.rateLimit().loginPerIp());
    rateLimiter.consume(
        "login:ip-user:" + ipKey + "|" + username, properties.rateLimit().loginPerIpAndUsername());

    Instant now = clock.instant();
    Optional<User> found =
        Usernames.isValid(username) ? users.findByUsernameForUpdate(username) : Optional.empty();

    if (found.isEmpty()) {
      passwordEncoder.matches(password, dummyHash());
      recordFailure(username, null, client, now, "UNKNOWN_USER");
      throw AuthenticationFailedException.invalidCredentials();
    }

    User user = found.get();
    boolean passwordMatches = passwordEncoder.matches(password, user.getPasswordHash());

    if (user.isLockedAt(now)) {
      recordFailure(username, user, client, now, "LOCKED");
      if (passwordMatches) {
        long minutes =
            Math.max(1, (Duration.between(now, user.getLockedUntil()).toSeconds() + 59) / 60);
        throw AuthenticationFailedException.accountLocked(minutes);
      }
      throw AuthenticationFailedException.invalidCredentials();
    }

    if (!passwordMatches) {
      boolean lockedNow =
          user.registerFailedLogin(
              now, properties.lockout().maxAttempts(), properties.lockout().duration());
      recordFailure(username, user, client, now, "BAD_PASSWORD");
      if (lockedNow) {
        audit.record(
            AuditEntry.of(AuditAction.ACCOUNT_LOCKED)
                .entity(ENTITY_USER, user.getPublicId().toString())
                .after(Map.of("lockedUntil", user.getLockedUntil().toString()))
                .client(client)
                .build());
      }
      throw AuthenticationFailedException.invalidCredentials();
    }

    if (!user.isActive()) {
      recordFailure(username, user, client, now, "INACTIVE");
      throw AuthenticationFailedException.invalidCredentials();
    }

    user.registerSuccessfulLogin(now);
    if (passwordEncoder.upgradeEncoding(user.getPasswordHash())) {
      user.upgradePasswordHash(passwordEncoder.encode(password));
    }
    loginAttempts.save(new LoginAttempt(username, user.getId(), client.ip(), true, now));
    audit.record(
        AuditEntry.of(AuditAction.LOGIN_SUCCESS)
            .actor(user.getId(), user.getRole().getCode())
            .entity(ENTITY_USER, user.getPublicId().toString())
            .client(client)
            .build());
    return issueTokens(user, UUID.randomUUID(), client, now);
  }

  // ---------------------------------------------------------------- refresh

  @Transactional(noRollbackFor = AuthenticationFailedException.class)
  public TokenResponse refresh(String rawToken, ClientInfo client) {
    if (!OpaqueTokens.looksValid(rawToken)) {
      throw AuthenticationFailedException.invalidRefreshToken();
    }
    Instant now = clock.instant();
    RefreshToken token =
        refreshTokens
            .findByTokenHashForUpdate(OpaqueTokens.hash(rawToken))
            .orElseThrow(AuthenticationFailedException::invalidRefreshToken);
    rateLimiter.consume(
        "refresh:user:" + token.getUserId(), properties.rateLimit().refreshPerUser());

    User user =
        users
            .findByIdForUpdate(token.getUserId())
            .orElseThrow(AuthenticationFailedException::invalidRefreshToken);

    if (token.isRevoked()) {
      if (token.getRevokeReason() == RefreshTokenRevokeReason.ROTATED) {
        // A token that was already exchanged is being used again: assume it was stolen and end
        // the whole sign-in (docs/08 §2.2).
        int revoked =
            refreshTokens.revokeFamily(
                token.getFamilyId(), now, RefreshTokenRevokeReason.REUSE_DETECTED);
        log.warn("Refresh token reuse detected; {} token(s) revoked", revoked);
        audit.record(
            AuditEntry.of(AuditAction.TOKEN_REUSE_DETECTED)
                .entity(ENTITY_USER, user.getPublicId().toString())
                .after(Map.of("family", token.getFamilyId().toString()))
                .client(client)
                .build());
      }
      throw AuthenticationFailedException.invalidRefreshToken();
    }
    if (token.isExpiredAt(now)) {
      throw AuthenticationFailedException.invalidRefreshToken();
    }
    if (!user.isActive()) {
      token.revoke(now, RefreshTokenRevokeReason.USER_DEACTIVATED);
      throw AuthenticationFailedException.invalidRefreshToken();
    }

    Issued issued = issue(user, token.getFamilyId(), client, now);
    token.rotateTo(issued.refreshToken(), now);
    return issued.response();
  }

  // ---------------------------------------------------------------- sign-out

  /** Revokes the given refresh token if it belongs to the caller. Idempotent. */
  @Transactional
  public void logout(AuthenticatedUser me, String rawRefreshToken, ClientInfo client) {
    Instant now = clock.instant();
    if (OpaqueTokens.looksValid(rawRefreshToken)) {
      refreshTokens
          .findByTokenHashForUpdate(OpaqueTokens.hash(rawRefreshToken))
          .filter(t -> t.getUserId() == me.userId())
          .ifPresent(t -> t.revoke(now, RefreshTokenRevokeReason.LOGOUT));
    }
    audit.record(
        AuditEntry.of(AuditAction.LOGOUT)
            .actor(me.userId(), me.role())
            .entity(ENTITY_USER, me.publicId().toString())
            .client(client)
            .build());
  }

  // ---------------------------------------------------------------- password change

  /**
   * Changes the caller's password, ends every other session and returns fresh tokens for this one.
   */
  @Transactional
  public TokenResponse changePassword(
      AuthenticatedUser me, String currentPassword, String newPassword, ClientInfo client) {
    rateLimiter.consume(
        "password-change:user:" + me.userId(), properties.rateLimit().passwordChangePerUser());
    User user =
        users.findByIdForUpdate(me.userId()).orElseThrow(() -> new NotFoundException("User"));

    if (!passwordEncoder.matches(currentPassword, user.getPasswordHash())) {
      throw ValidationFailedException.of("currentPassword", "is incorrect");
    }
    List<FieldDetail> problems =
        passwordPolicy.check(newPassword, user.getUsername()).stream()
            .map(message -> new FieldDetail("newPassword", message))
            .toList();
    if (!problems.isEmpty()) {
      throw new ValidationFailedException(problems);
    }
    if (passwordEncoder.matches(newPassword, user.getPasswordHash())) {
      throw ValidationFailedException.of(
          "newPassword", "must be different from the current password");
    }

    Instant now = clock.instant();
    user.changePassword(passwordEncoder.encode(newPassword), now);
    refreshTokens.revokeAllForUser(user.getId(), now, RefreshTokenRevokeReason.PASSWORD_CHANGED);
    sessionValidator.evict(user.getPublicId());
    audit.record(
        AuditEntry.of(AuditAction.PASSWORD_CHANGED)
            .actor(user.getId(), user.getRole().getCode())
            .entity(ENTITY_USER, user.getPublicId().toString())
            .client(client)
            .build());
    return issueTokens(user, UUID.randomUUID(), client, now);
  }

  // ---------------------------------------------------------------- other sessions

  /**
   * "Sign out other devices": every other sign-in ends; this one continues with fresh tokens (the
   * token version changes, so the current access token is replaced too).
   */
  @Transactional(noRollbackFor = AuthenticationFailedException.class)
  public TokenResponse logoutOthers(
      AuthenticatedUser me, String rawRefreshToken, ClientInfo client) {
    Instant now = clock.instant();
    RefreshToken current =
        OpaqueTokens.looksValid(rawRefreshToken)
            ? refreshTokens
                .findByTokenHashForUpdate(OpaqueTokens.hash(rawRefreshToken))
                .orElse(null)
            : null;
    if (current == null
        || current.getUserId() != me.userId()
        || current.isRevoked()
        || current.isExpiredAt(now)) {
      throw AuthenticationFailedException.invalidRefreshToken();
    }
    User user =
        users.findByIdForUpdate(me.userId()).orElseThrow(() -> new NotFoundException("User"));
    int revoked =
        refreshTokens.revokeOtherFamilies(
            user.getId(), current.getFamilyId(), now, RefreshTokenRevokeReason.SIGN_OUT_ALL);
    user.invalidateSessions(user.getId());
    sessionValidator.evict(user.getPublicId());
    Issued issued = issue(user, current.getFamilyId(), client, now);
    current.rotateTo(issued.refreshToken(), now);
    audit.record(
        AuditEntry.of(AuditAction.SESSIONS_REVOKED_OTHERS)
            .actor(user.getId(), user.getRole().getCode())
            .entity(ENTITY_USER, user.getPublicId().toString())
            .after(Map.of("revokedRefreshTokens", revoked))
            .client(client)
            .build());
    return issued.response();
  }

  /** Emergency (docs/08 §8): every user, including the caller, must sign in again. */
  @Transactional
  public int revokeAllSessions(AuthenticatedUser me, ClientInfo client) {
    Instant now = clock.instant();
    int revoked = refreshTokens.revokeEverything(now, RefreshTokenRevokeReason.SIGN_OUT_ALL);
    int usersAffected = users.invalidateAllSessions();
    sessionValidator.evictAll();
    audit.record(
        AuditEntry.of(AuditAction.SESSIONS_REVOKED_ALL)
            .actor(me.userId(), me.role())
            .after(Map.of("users", usersAffected, "revokedRefreshTokens", revoked))
            .client(client)
            .build());
    return usersAffected;
  }

  // ---------------------------------------------------------------- me

  @Transactional(readOnly = true)
  public CurrentUserResponse me(AuthenticatedUser me) {
    User user = users.findById(me.userId()).orElseThrow(() -> new NotFoundException("User"));
    return toResponse(user, roles.findPermissionCodes(user.getRole().getId()));
  }

  // ---------------------------------------------------------------- helpers

  private record Issued(TokenResponse response, RefreshToken refreshToken) {}

  private TokenResponse issueTokens(User user, UUID familyId, ClientInfo client, Instant now) {
    return issue(user, familyId, client, now).response();
  }

  private Issued issue(User user, UUID familyId, ClientInfo client, Instant now) {
    List<String> permissions = roles.findPermissionCodes(user.getRole().getId());
    IssuedToken access =
        jwtService.issue(
            user.getPublicId(),
            user.getRole().getCode(),
            permissions,
            user.getTokenVersion(),
            user.isMustChangePassword());
    String refreshValue = OpaqueTokens.generate();
    Instant refreshExpiresAt = now.plus(Duration.ofDays(properties.jwt().refreshTtlDays()));
    RefreshToken refreshToken =
        refreshTokens.save(
            new RefreshToken(
                user.getId(),
                OpaqueTokens.hash(refreshValue),
                familyId,
                now,
                refreshExpiresAt,
                client.ip(),
                client.userAgent()));
    return new Issued(
        new TokenResponse(
            access.value(),
            access.expiresAt(),
            refreshValue,
            refreshExpiresAt,
            toResponse(user, permissions)),
        refreshToken);
  }

  private static CurrentUserResponse toResponse(User user, List<String> permissions) {
    return new CurrentUserResponse(
        user.getPublicId(),
        user.getUsername(),
        user.getFullName(),
        user.getRole().getCode(),
        permissions,
        user.isMustChangePassword());
  }

  private void recordFailure(
      String username, User user, ClientInfo client, Instant now, String reason) {
    String logged =
        username.length() > MAX_LOGGED_USERNAME
            ? username.substring(0, MAX_LOGGED_USERNAME)
            : username;
    loginAttempts.save(
        new LoginAttempt(logged, user == null ? null : user.getId(), client.ip(), false, now));
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("username", logged);
    details.put("reason", reason);
    audit.record(
        AuditEntry.of(AuditAction.LOGIN_FAILED)
            .entity(ENTITY_USER, user == null ? null : user.getPublicId().toString())
            .after(details)
            .client(client)
            .build());
  }

  private String dummyHash() {
    String hash = dummyHash;
    if (hash == null) {
      hash = passwordEncoder.encode(OpaqueTokens.generate());
      dummyHash = hash;
    }
    return hash;
  }
}
