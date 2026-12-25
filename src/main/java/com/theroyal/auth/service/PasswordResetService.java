package com.theroyal.auth.service;

import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.auth.dto.ResetLinkResponse;
import com.theroyal.auth.dto.ResetTokenStatus;
import com.theroyal.auth.entity.PasswordResetToken;
import com.theroyal.auth.entity.RefreshTokenRevokeReason;
import com.theroyal.auth.password.PasswordPolicy;
import com.theroyal.auth.repository.PasswordResetTokenRepository;
import com.theroyal.auth.repository.RefreshTokenRepository;
import com.theroyal.common.api.ApiErrorResponse.FieldDetail;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.security.ClientInfo;
import com.theroyal.security.RateLimiter;
import com.theroyal.security.SecurityProperties;
import com.theroyal.security.SessionValidator;
import com.theroyal.user.entity.User;
import com.theroyal.user.repository.UserRepository;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * One-time password reset links (D-19): created by an admin, valid 30 minutes, single use. Creating
 * a new link cancels older unused ones for the same user.
 */
@Service
public class PasswordResetService {

  static final Duration LINK_TTL = Duration.ofMinutes(30);

  private final PasswordResetTokenRepository resetTokens;
  private final RefreshTokenRepository refreshTokens;
  private final UserRepository users;
  private final PasswordEncoder passwordEncoder;
  private final PasswordPolicy passwordPolicy;
  private final SessionValidator sessionValidator;
  private final RateLimiter rateLimiter;
  private final SecurityProperties properties;
  private final AuditService audit;
  private final Clock clock;

  public PasswordResetService(
      PasswordResetTokenRepository resetTokens,
      RefreshTokenRepository refreshTokens,
      UserRepository users,
      PasswordEncoder passwordEncoder,
      PasswordPolicy passwordPolicy,
      SessionValidator sessionValidator,
      RateLimiter rateLimiter,
      SecurityProperties properties,
      AuditService audit,
      Clock clock) {
    this.resetTokens = resetTokens;
    this.refreshTokens = refreshTokens;
    this.users = users;
    this.passwordEncoder = passwordEncoder;
    this.passwordPolicy = passwordPolicy;
    this.sessionValidator = sessionValidator;
    this.rateLimiter = rateLimiter;
    this.properties = properties;
    this.audit = audit;
    this.clock = clock;
  }

  /** Caller owns the transaction and has checked the permission and the target user. */
  @Transactional(propagation = Propagation.MANDATORY)
  public ResetLinkResponse createLink(User user, long actorId) {
    Instant now = clock.instant();
    resetTokens.findByUserIdAndUsedAtIsNull(user.getId()).forEach(t -> t.consume(now));
    String token = OpaqueTokens.generate();
    Instant expiresAt = now.plus(LINK_TTL);
    resetTokens.save(
        new PasswordResetToken(user.getId(), OpaqueTokens.hash(token), now, expiresAt, actorId));
    return new ResetLinkResponse(token, expiresAt);
  }

  @Transactional(readOnly = true)
  public ResetTokenStatus check(String token, ClientInfo client) {
    limit(client);
    if (!OpaqueTokens.looksValid(token)) {
      return new ResetTokenStatus(false, null);
    }
    Instant now = clock.instant();
    return resetTokens
        .findByTokenHash(OpaqueTokens.hash(token))
        .filter(t -> t.isUsableAt(now))
        .map(t -> new ResetTokenStatus(true, t.getExpiresAt()))
        .orElse(new ResetTokenStatus(false, null));
  }

  /** Sets the password chosen by the user. No change-on-next-login: they just chose it. */
  @Transactional
  public void reset(String token, String newPassword, ClientInfo client) {
    limit(client);
    Instant now = clock.instant();
    PasswordResetToken resetToken =
        OpaqueTokens.looksValid(token)
            ? resetTokens.findByTokenHashForUpdate(OpaqueTokens.hash(token)).orElse(null)
            : null;
    if (resetToken == null || !resetToken.isUsableAt(now)) {
      throw invalidLink();
    }
    User user =
        users
            .findByIdForUpdate(resetToken.getUserId())
            .orElseThrow(PasswordResetService::invalidLink);
    if (!user.isActive()) {
      throw invalidLink();
    }
    List<FieldDetail> problems =
        passwordPolicy.check(newPassword, user.getUsername()).stream()
            .map(message -> new FieldDetail("newPassword", message))
            .toList();
    if (!problems.isEmpty()) {
      throw new ValidationFailedException(problems);
    }
    resetToken.consume(now);
    user.resetPasswordByLink(passwordEncoder.encode(newPassword), now);
    refreshTokens.revokeAllForUser(user.getId(), now, RefreshTokenRevokeReason.PASSWORD_RESET);
    sessionValidator.evict(user.getPublicId());
    audit.record(
        AuditEntry.of(AuditAction.PASSWORD_RESET_BY_LINK)
            .actor(user.getId(), user.getRole().getCode())
            .entity("USER", user.getPublicId().toString())
            .after(Map.of("linkCreatedBy", String.valueOf(resetToken.getCreatedBy())))
            .client(client)
            .build());
  }

  private void limit(ClientInfo client) {
    rateLimiter.consume(
        "reset:ip:" + (client.ip() == null ? "unknown" : client.ip()),
        properties.rateLimit().loginPerIp());
  }

  private static BusinessRuleException invalidLink() {
    return new BusinessRuleException(
        "RESET_LINK_INVALID",
        "This reset link is invalid or has expired. Ask your admin for a new one.");
  }
}
