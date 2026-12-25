package com.theroyal.auth.service;

import com.theroyal.auth.entity.RefreshTokenRevokeReason;
import com.theroyal.auth.password.TemporaryPasswordGenerator;
import com.theroyal.auth.repository.RefreshTokenRepository;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.security.SessionValidator;
import com.theroyal.user.Usernames;
import com.theroyal.user.entity.Role;
import com.theroyal.user.entity.User;
import com.theroyal.user.repository.RoleRepository;
import com.theroyal.user.repository.UserRepository;
import java.time.Clock;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Login-account operations used by other modules (employees today): create a login with a temporary
 * password, reset it, (de)activate. Callers own the transaction and the audit entry.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class AccountService {

  private final UserRepository users;
  private final RoleRepository roles;
  private final RefreshTokenRepository refreshTokens;
  private final PasswordEncoder passwordEncoder;
  private final TemporaryPasswordGenerator temporaryPasswords;
  private final SessionValidator sessionValidator;
  private final Clock clock;

  public AccountService(
      UserRepository users,
      RoleRepository roles,
      RefreshTokenRepository refreshTokens,
      PasswordEncoder passwordEncoder,
      TemporaryPasswordGenerator temporaryPasswords,
      SessionValidator sessionValidator,
      Clock clock) {
    this.users = users;
    this.roles = roles;
    this.refreshTokens = refreshTokens;
    this.passwordEncoder = passwordEncoder;
    this.temporaryPasswords = temporaryPasswords;
    this.sessionValidator = sessionValidator;
    this.clock = clock;
  }

  /** A new login and its temporary password (to show once; never stored or logged). */
  public record CreatedLogin(User user, String temporaryPassword) {
    @Override
    public String toString() {
      return "CreatedLogin[user=" + user.getUsername() + ", temporaryPassword=***]";
    }
  }

  @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
  public boolean isUsernameAvailable(String raw) {
    String username = Usernames.normalize(raw);
    return Usernames.isValid(username) && !users.existsByUsername(username);
  }

  public CreatedLogin createLogin(
      String rawUsername, String roleCode, String fullName, String mobile, long actorId) {
    String username = Usernames.normalize(rawUsername);
    if (!Usernames.isValid(username)) {
      throw ValidationFailedException.of("username", Usernames.RULE);
    }
    if (users.existsByUsername(username)) {
      throw ValidationFailedException.of("username", "is already taken");
    }
    Role role = roles.findByCode(roleCode).orElseThrow();
    String temporary = temporaryPasswords.generate();
    User user =
        users.save(
            User.create(
                username,
                passwordEncoder.encode(temporary),
                role,
                fullName,
                mobile,
                true,
                actorId));
    return new CreatedLogin(user, temporary);
  }

  /** New temporary password; unlocks; ends every session. Returns it to show once. */
  public String resetToTemporaryPassword(User user, long actorId) {
    String temporary = temporaryPasswords.generate();
    user.setTemporaryPassword(passwordEncoder.encode(temporary), actorId);
    endSessions(user, RefreshTokenRevokeReason.PASSWORD_RESET);
    return temporary;
  }

  public void deactivate(User user, long actorId) {
    user.deactivate(actorId);
    endSessions(user, RefreshTokenRevokeReason.USER_DEACTIVATED);
  }

  public void activate(User user, long actorId) {
    user.activate(actorId);
    sessionValidator.evict(user.getPublicId());
  }

  private void endSessions(User user, RefreshTokenRevokeReason reason) {
    refreshTokens.revokeAllForUser(user.getId(), clock.instant(), reason);
    sessionValidator.evict(user.getPublicId());
  }
}
