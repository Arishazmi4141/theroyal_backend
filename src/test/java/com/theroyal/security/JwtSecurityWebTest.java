package com.theroyal.security;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.support.TestSecrets;
import com.theroyal.support.WebSliceTest;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RestController;

/** The token filter and method security, end to end in the web layer (no database). */
@WebMvcTest(controllers = JwtSecurityWebTest.Probe.class)
@Import(JwtSecurityWebTest.Probe.class)
class JwtSecurityWebTest extends WebSliceTest {

  @RestController
  static class Probe {

    @GetMapping("/api/v1/probe/customers")
    @PreAuthorize("hasAuthority('CUSTOMER_MANAGE')")
    ApiResponse<String> customers(@AuthenticationPrincipal AuthenticatedUser me) {
      return ApiResponse.ok(me.publicId() + "/" + me.userId());
    }

    @GetMapping("/api/v1/auth/me")
    @PreAuthorize("hasAuthority('AUTH_SELF')")
    ApiResponse<String> me() {
      return ApiResponse.ok("me");
    }

    @PostMapping("/api/v1/auth/login")
    ApiResponse<String> login() {
      return ApiResponse.ok("login");
    }
  }

  @Autowired MockMvc mvc;
  @Autowired JwtService jwt;

  final UUID subject = UUID.randomUUID();

  @BeforeEach
  void sessionIsValid() {
    when(sessionValidator.validate(any())).thenReturn(Optional.of(7L));
  }

  String token(List<String> permissions, boolean passwordChangeRequired) {
    return jwt.issue(subject, "ADMIN", permissions, 0, passwordChangeRequired).value();
  }

  @Test
  void validTokenWithPermissionPasses() throws Exception {
    mvc.perform(
            get("/api/v1/probe/customers")
                .header("Authorization", "Bearer " + token(List.of("CUSTOMER_MANAGE"), false)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data").value(subject + "/7"));
  }

  @Test
  void validTokenWithoutPermissionIs403AndAudited() throws Exception {
    mvc.perform(
            get("/api/v1/probe/customers")
                .header("Authorization", "Bearer " + token(List.of("AUTH_SELF"), false)))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    verify(accessDeniedRecorder).record(any());
  }

  @Test
  void roleNameAloneGrantsNothing() throws Exception {
    // The token says ADMIN, but endpoints check permissions, not role names.
    mvc.perform(
            get("/api/v1/probe/customers")
                .header("Authorization", "Bearer " + token(List.of(), false)))
        .andExpect(status().isForbidden());
  }

  @Test
  void expiredTokenIs401TokenExpired() throws Exception {
    Clock past = Clock.fixed(Instant.now().minus(Duration.ofHours(1)), ZoneId.of("Asia/Kolkata"));
    String expired =
        new JwtService(JwtServiceTest.props(TestSecrets.jwtSecret()), past)
            .issue(subject, "ADMIN", List.of("CUSTOMER_MANAGE"), 0, false)
            .value();
    mvc.perform(get("/api/v1/probe/customers").header("Authorization", "Bearer " + expired))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("TOKEN_EXPIRED"));
  }

  @Test
  void endedSessionIs401() throws Exception {
    when(sessionValidator.validate(any())).thenReturn(Optional.empty());
    mvc.perform(
            get("/api/v1/probe/customers")
                .header("Authorization", "Bearer " + token(List.of("CUSTOMER_MANAGE"), false)))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("SESSION_ENDED"));
  }

  @Test
  void malformedTokenIs401() throws Exception {
    mvc.perform(get("/api/v1/probe/customers").header("Authorization", "Bearer abc.def.ghi"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));
    verifyNoInteractions(accessDeniedRecorder);
  }

  @Test
  void passwordChangeRequiredBlocksEverythingButTheAllowList() throws Exception {
    String token = token(List.of("CUSTOMER_MANAGE", "AUTH_SELF"), true);
    mvc.perform(get("/api/v1/probe/customers").header("Authorization", "Bearer " + token))
        .andExpect(status().isForbidden())
        .andExpect(jsonPath("$.error.code").value("PASSWORD_CHANGE_REQUIRED"));
    mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
        .andExpect(status().isOk());
  }

  @Test
  void staleTokenDoesNotBlockSignIn() throws Exception {
    mvc.perform(post("/api/v1/auth/login").header("Authorization", "Bearer expired.or.garbage"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data").value("login"));
  }
}
