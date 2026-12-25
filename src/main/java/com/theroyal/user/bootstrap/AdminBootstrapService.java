package com.theroyal.user.bootstrap;

import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.auth.password.PasswordPolicy;
import com.theroyal.user.Usernames;
import com.theroyal.user.entity.Role;
import com.theroyal.user.entity.User;
import com.theroyal.user.repository.RoleRepository;
import com.theroyal.user.repository.UserRepository;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Creates the first administrator when none exists (docs/06 §5): no admin is ever seeded by a
 * migration, and the password must be changed at the first sign-in.
 */
@Service
public class AdminBootstrapService {

  private final UserRepository users;
  private final RoleRepository roles;
  private final PasswordEncoder passwordEncoder;
  private final PasswordPolicy passwordPolicy;
  private final AuditService audit;

  public AdminBootstrapService(
      UserRepository users,
      RoleRepository roles,
      PasswordEncoder passwordEncoder,
      PasswordPolicy passwordPolicy,
      AuditService audit) {
    this.users = users;
    this.roles = roles;
    this.passwordEncoder = passwordEncoder;
    this.passwordPolicy = passwordPolicy;
    this.audit = audit;
  }

  /**
   * @return the created username, or empty when an administrator already exists
   * @throws IllegalStateException when the configured username or password is not acceptable
   */
  @Transactional
  public Optional<String> createIfNoAdmin(String rawUsername, String password, String fullName) {
    if (users.existsByRoleCode(Role.ADMIN)) {
      return Optional.empty();
    }
    String username = Usernames.normalize(rawUsername);
    if (!Usernames.isValid(username)) {
      throw new IllegalStateException(
          "APP_BOOTSTRAP_ADMIN_USERNAME must be 3-40 characters: a-z, 0-9, '.', '_' or '-'");
    }
    if (users.existsByUsername(username)) {
      throw new IllegalStateException("APP_BOOTSTRAP_ADMIN_USERNAME is already taken");
    }
    List<String> problems = passwordPolicy.check(password, username);
    if (!problems.isEmpty()) {
      throw new IllegalStateException(
          "APP_BOOTSTRAP_ADMIN_PASSWORD " + String.join(", ", problems));
    }
    Role admin =
        roles
            .findByCode(Role.ADMIN)
            .orElseThrow(() -> new IllegalStateException("Role ADMIN is missing"));
    String name = fullName == null || fullName.isBlank() ? "Administrator" : fullName.strip();
    User user =
        users.save(
            User.create(username, passwordEncoder.encode(password), admin, name, null, true, null));
    audit.record(
        AuditEntry.of(AuditAction.ADMIN_BOOTSTRAPPED)
            .entity("USER", user.getPublicId().toString())
            .after(Map.of("username", username, "role", Role.ADMIN))
            .build());
    return Optional.of(username);
  }
}
