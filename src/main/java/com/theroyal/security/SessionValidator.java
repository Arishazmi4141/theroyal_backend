package com.theroyal.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.theroyal.user.SessionState;
import com.theroyal.user.entity.UserStatus;
import com.theroyal.user.repository.UserRepository;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * Checks on every request that the token's user is still active and that the token version still
 * matches (docs/08 §2.3). Results are cached for a short time so the database is not hit on every
 * call; changes made by this instance evict the entry at once and again after commit.
 */
@Component
public class SessionValidator {

  static final Duration CACHE_TTL = Duration.ofSeconds(30);

  private final UserRepository users;
  private final Cache<UUID, SessionState> cache =
      Caffeine.newBuilder().expireAfterWrite(CACHE_TTL).maximumSize(10_000).build();

  public SessionValidator(UserRepository users) {
    this.users = users;
  }

  /** The user's internal id if the session described by the claims is still valid. */
  public Optional<Long> validate(AccessTokenClaims claims) {
    SessionState state = cache.get(claims.subject(), id -> users.findSessionState(id).orElse(null));
    if (state == null
        || state.status() != UserStatus.ACTIVE
        || state.tokenVersion() != claims.tokenVersion()) {
      return Optional.empty();
    }
    return Optional.of(state.userId());
  }

  /** Call after changing a user's status or token version. */
  public void evict(UUID publicId) {
    cache.invalidate(publicId);
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
              cache.invalidate(publicId);
            }
          });
    }
  }

  /** After a bulk change (sign everyone out). */
  public void evictAll() {
    cache.invalidateAll();
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(
          new TransactionSynchronization() {
            @Override
            public void afterCompletion(int status) {
              cache.invalidateAll();
            }
          });
    }
  }
}
