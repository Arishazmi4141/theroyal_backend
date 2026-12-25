package com.theroyal.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.audit.entity.AuditLog;
import com.theroyal.audit.repository.AuditLogRepository;
import com.theroyal.auth.entity.LoginAttempt;
import com.theroyal.auth.entity.RefreshToken;
import com.theroyal.auth.entity.RefreshTokenRevokeReason;
import com.theroyal.auth.repository.LoginAttemptRepository;
import com.theroyal.auth.repository.RefreshTokenRepository;
import com.theroyal.auth.service.OpaqueTokens;
import com.theroyal.security.Permissions;
import com.theroyal.security.SessionValidator;
import com.theroyal.support.IntegrationTest;
import com.theroyal.user.entity.Role;
import com.theroyal.user.entity.User;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;

/** Sign-in, lock-out, refresh rotation, reuse detection, sign-out and password change. */
class AuthFlowIT extends IntegrationTest {

  @Autowired RefreshTokenRepository refreshTokens;
  @Autowired LoginAttemptRepository loginAttempts;
  @Autowired AuditLogRepository auditLogs;
  @Autowired SessionValidator sessionValidator;

  ResultActions login(String username, String password) throws Exception {
    return call(
        postJson(
            "/api/v1/auth/login",
            json.writeValueAsString(java.util.Map.of("username", username, "password", password))));
  }

  ResultActions refresh(String token) throws Exception {
    return call(
        postJson(
            "/api/v1/auth/refresh",
            json.writeValueAsString(java.util.Map.of("refreshToken", token))));
  }

  JsonNode loginOk(User user) throws Exception {
    return body(login(user.getUsername(), PASSWORD).andExpect(status().isOk())).get("data");
  }

  List<String> auditActions(User user) {
    return auditLogs
        .findByEntityTypeAndEntityIdOrderByIdAsc("USER", user.getPublicId().toString())
        .stream()
        .map(AuditLog::getAction)
        .toList();
  }

  @Nested
  class SignIn {

    @Test
    void returnsTokensAndTheUserWithoutInternalIds() throws Exception {
      User user = createUser(Role.ADMIN, PASSWORD, true);

      JsonNode data =
          body(login(user.getUsername(), PASSWORD)
                  .andExpect(status().isOk())
                  .andExpect(
                      header()
                          .string(
                              "Cache-Control", org.hamcrest.Matchers.containsString("no-store")))
                  .andExpect(jsonPath("$.success").value(true)))
              .get("data");

      assertThat(data.get("accessToken").asText()).contains(".");
      assertThat(OpaqueTokens.looksValid(data.get("refreshToken").asText())).isTrue();
      assertThat(Instant.parse(data.get("accessTokenExpiresAt").asText()))
          .isBetween(Instant.now().plusSeconds(14 * 60), Instant.now().plusSeconds(16 * 60));
      JsonNode me = data.get("user");
      assertThat(me.get("publicId").asText()).isEqualTo(user.getPublicId().toString());
      assertThat(me.get("role").asText()).isEqualTo("ADMIN");
      assertThat(me.get("mustChangePassword").asBoolean()).isTrue();
      assertThat(me.has("id")).isFalse();
      assertThat(me.get("permissions")).hasSize(Permissions.class.getFields().length);

      // Only the hash is stored.
      RefreshToken stored =
          refreshTokens
              .findByTokenHash(OpaqueTokens.hash(data.get("refreshToken").asText()))
              .orElseThrow();
      assertThat(stored.getTokenHash()).hasSize(64).isNotEqualTo(data.get("refreshToken").asText());

      assertThat(users.findById(user.getId()).orElseThrow().getLastLoginAt()).isNotNull();
      assertThat(loginAttempts.findByUsernameOrderByIdAsc(user.getUsername()))
          .extracting(LoginAttempt::isSuccess)
          .containsExactly(true);
      assertThat(auditActions(user)).containsExactly("LOGIN_SUCCESS");
    }

    @Test
    void usernameIsCaseInsensitiveAndTrimmed() throws Exception {
      User user = createUser(Role.EMPLOYEE, PASSWORD, false);
      login("  " + user.getUsername().toUpperCase() + " ", PASSWORD).andExpect(status().isOk());
    }

    @Test
    void wrongPasswordAndUnknownUserLookIdentical() throws Exception {
      User user = createUser(Role.EMPLOYEE, PASSWORD, false);

      String wrongPassword =
          body(login(user.getUsername(), "Wrong-pass-1").andExpect(status().isUnauthorized()))
              .get("error")
              .toString();
      String unknownUser =
          body(login("it-nobody-" + System.nanoTime(), PASSWORD)
                  .andExpect(status().isUnauthorized()))
              .get("error")
              .toString();

      assertThat(wrongPassword).isEqualTo(unknownUser).contains("INVALID_CREDENTIALS");
      assertThat(users.findById(user.getId()).orElseThrow().getFailedLoginCount()).isEqualTo(1);
      assertThat(auditActions(user)).containsExactly("LOGIN_FAILED");
    }

    @Test
    void fiveWrongPasswordsLockTheAccount() throws Exception {
      User user = createUser(Role.EMPLOYEE, PASSWORD, false);
      for (int i = 0; i < 5; i++) {
        login(user.getUsername(), "Wrong-pass-" + i)
            .andExpect(status().isUnauthorized())
            .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));
      }

      User locked = users.findById(user.getId()).orElseThrow();
      assertThat(locked.getLockedUntil()).isAfter(Instant.now().plusSeconds(14 * 60));
      assertThat(auditActions(user)).contains("ACCOUNT_LOCKED");

      // Wrong password while locked: still the generic answer.
      login(user.getUsername(), "Wrong-pass-9")
          .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));
      // Right password while locked: told to wait, and no tokens.
      login(user.getUsername(), PASSWORD)
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.error.code").value("ACCOUNT_LOCKED"))
          .andExpect(jsonPath("$.data").doesNotExist());
      assertThat(refreshTokens.findAll()).noneMatch(t -> t.getUserId().equals(user.getId()));
    }

    @Test
    void inactiveUserCannotSignIn() throws Exception {
      User user = createUser(Role.EMPLOYEE, PASSWORD, false);
      jdbc.update("UPDATE users SET status = 'INACTIVE' WHERE id = ?", user.getId());

      login(user.getUsername(), PASSWORD)
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.error.code").value("INVALID_CREDENTIALS"));
    }

    @Test
    void malformedBodyIsAValidationError() throws Exception {
      call(postJson("/api/v1/auth/login", "{\"username\":\"\"}"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"));
    }
  }

  @Nested
  class Sessions {

    @Test
    void accessTokenOpensMe() throws Exception {
      User user = createUser(Role.EMPLOYEE, PASSWORD, false);
      String access = loginOk(user).get("accessToken").asText();

      JsonNode me =
          body(call(get("/api/v1/auth/me").header("Authorization", "Bearer " + access))
                  .andExpect(status().isOk()))
              .get("data");
      assertThat(me.get("username").asText()).isEqualTo(user.getUsername());
      assertThat(me.get("role").asText()).isEqualTo("EMPLOYEE");
      List<String> permissions =
          json.convertValue(
              me.get("permissions"),
              json.getTypeFactory().constructCollectionType(List.class, String.class));
      assertThat(permissions)
          .contains("COLLECTION_RECORD_ASSIGNED", "AUTH_SELF")
          .doesNotContain("CUSTOMER_MANAGE", "LOAN_WEEKLY_ALL", "DASHBOARD_ADMIN_VIEW");
    }

    @Test
    void refreshRotatesAndReuseEndsTheWholeSignIn() throws Exception {
      User user = createUser(Role.EMPLOYEE, PASSWORD, false);
      String first = loginOk(user).get("refreshToken").asText();

      JsonNode rotated = body(refresh(first).andExpect(status().isOk())).get("data");
      String second = rotated.get("refreshToken").asText();
      assertThat(second).isNotEqualTo(first);

      RefreshToken old = refreshTokens.findByTokenHash(OpaqueTokens.hash(first)).orElseThrow();
      assertThat(old.getRevokeReason()).isEqualTo(RefreshTokenRevokeReason.ROTATED);
      assertThat(old.getReplacedById()).isNotNull();

      // The old token comes back (stolen copy): rejected, and the new one dies with it.
      refresh(first)
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.error.code").value("INVALID_REFRESH_TOKEN"));
      refresh(second).andExpect(status().isUnauthorized());
      assertThat(refreshTokens.findByFamilyIdOrderByIdAsc(old.getFamilyId()))
          .allMatch(RefreshToken::isRevoked);
      assertThat(auditActions(user)).contains("TOKEN_REUSE_DETECTED");
    }

    @Test
    void garbageRefreshTokenIsRejected() throws Exception {
      refresh("not-a-token").andExpect(status().isUnauthorized());
      refresh(OpaqueTokens.generate()).andExpect(status().isUnauthorized());
    }

    @Test
    void logoutRevokesTheRefreshToken() throws Exception {
      User user = createUser(Role.EMPLOYEE, PASSWORD, false);
      JsonNode tokens = loginOk(user);
      String refreshToken = tokens.get("refreshToken").asText();

      call(postJson(
                  "/api/v1/auth/logout",
                  json.writeValueAsString(java.util.Map.of("refreshToken", refreshToken)))
              .bearer(tokens.get("accessToken").asText()))
          .andExpect(status().isOk());

      refresh(refreshToken).andExpect(status().isUnauthorized());
      assertThat(
              refreshTokens
                  .findByTokenHash(OpaqueTokens.hash(refreshToken))
                  .orElseThrow()
                  .getRevokeReason())
          .isEqualTo(RefreshTokenRevokeReason.LOGOUT);
    }

    @Test
    void deactivationEndsSessionsImmediately() throws Exception {
      User user = createUser(Role.EMPLOYEE, PASSWORD, false);
      JsonNode tokens = loginOk(user);
      String access = tokens.get("accessToken").asText();

      // What the employee module will do on deactivation: status + token version, then evict.
      jdbc.update(
          "UPDATE users SET status = 'INACTIVE', token_version = token_version + 1 WHERE id = ?",
          user.getId());
      sessionValidator.evict(user.getPublicId());

      call(get("/api/v1/auth/me").header("Authorization", "Bearer " + access))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.error.code").value("SESSION_ENDED"));
      refresh(tokens.get("refreshToken").asText()).andExpect(status().isUnauthorized());
    }

    @Test
    void tamperedAccessTokenIsRejected() throws Exception {
      User user = createUser(Role.EMPLOYEE, PASSWORD, false);
      String access = loginOk(user).get("accessToken").asText();
      String tampered =
          access.substring(0, access.length() - 2) + (access.endsWith("A") ? "BB" : "AA");

      call(get("/api/v1/auth/me").header("Authorization", "Bearer " + tampered))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));
    }
  }

  @Nested
  class PasswordChange {

    @Test
    void temporaryPasswordAllowsOnlyChangePasswordMeAndLogout() throws Exception {
      User user = createUser(Role.ADMIN, PASSWORD, true);
      String access = loginOk(user).get("accessToken").asText();

      call(get("/api/v1/auth/me").header("Authorization", "Bearer " + access))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.data.mustChangePassword").value(true));
      call(get("/api/v1/customers").header("Authorization", "Bearer " + access))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.error.code").value("PASSWORD_CHANGE_REQUIRED"));
    }

    @Test
    void changingThePasswordIssuesNewTokensAndEndsOldSessions() throws Exception {
      User user = createUser(Role.ADMIN, PASSWORD, true);
      JsonNode old = loginOk(user);
      String oldAccess = old.get("accessToken").asText();

      JsonNode fresh =
          body(call(postJson(
                          "/api/v1/auth/change-password",
                          "{\"currentPassword\":\""
                              + PASSWORD
                              + "\",\"newPassword\":\"River-Stone-77\"}")
                      .bearer(oldAccess))
                  .andExpect(status().isOk()))
              .get("data");

      assertThat(fresh.get("user").get("mustChangePassword").asBoolean()).isFalse();
      User changed = users.findById(user.getId()).orElseThrow();
      assertThat(changed.isMustChangePassword()).isFalse();
      assertThat(changed.getPasswordChangedAt()).isNotNull();
      assertThat(changed.getTokenVersion()).isEqualTo(user.getTokenVersion() + 1);
      assertThat(changed.getPasswordHash()).startsWith("{bcrypt}");

      // Old access token and old refresh token no longer work; the new ones do.
      call(get("/api/v1/auth/me").header("Authorization", "Bearer " + oldAccess))
          .andExpect(jsonPath("$.error.code").value("SESSION_ENDED"));
      refresh(old.get("refreshToken").asText()).andExpect(status().isUnauthorized());
      call(get("/api/v1/auth/me")
              .header("Authorization", "Bearer " + fresh.get("accessToken").asText()))
          .andExpect(status().isOk());
      refresh(fresh.get("refreshToken").asText()).andExpect(status().isOk());

      login(user.getUsername(), PASSWORD).andExpect(status().isUnauthorized());
      login(user.getUsername(), "River-Stone-77").andExpect(status().isOk());
      assertThat(auditActions(user)).contains("PASSWORD_CHANGED");
    }

    @Test
    void wrongCurrentPasswordAndWeakNewPasswordAreFieldErrors() throws Exception {
      User user = createUser(Role.EMPLOYEE, PASSWORD, true);
      String access = loginOk(user).get("accessToken").asText();

      call(postJson(
                  "/api/v1/auth/change-password",
                  "{\"currentPassword\":\"Nope-1234\",\"newPassword\":\"River-Stone-77\"}")
              .bearer(access))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.error.details[0].field").value("currentPassword"));

      call(postJson(
                  "/api/v1/auth/change-password",
                  "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"password1\"}")
              .bearer(access))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.error.details[0].field").value("newPassword"))
          .andExpect(jsonPath("$.error.details[0].message").value("is too common"));

      call(postJson(
                  "/api/v1/auth/change-password",
                  "{\"currentPassword\":\"" + PASSWORD + "\",\"newPassword\":\"" + PASSWORD + "\"}")
              .bearer(access))
          .andExpect(status().isBadRequest())
          .andExpect(
              jsonPath("$.error.details[0].message")
                  .value("must be different from the current password"));
    }
  }
}
