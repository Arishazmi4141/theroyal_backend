package com.theroyal.auth.controller;

import com.theroyal.auth.dto.ChangePasswordRequest;
import com.theroyal.auth.dto.CurrentUserResponse;
import com.theroyal.auth.dto.LoginRequest;
import com.theroyal.auth.dto.LogoutRequest;
import com.theroyal.auth.dto.RefreshRequest;
import com.theroyal.auth.dto.ResetPasswordRequest;
import com.theroyal.auth.dto.ResetTokenRequest;
import com.theroyal.auth.dto.ResetTokenStatus;
import com.theroyal.auth.dto.TokenResponse;
import com.theroyal.auth.service.AuthService;
import com.theroyal.auth.service.PasswordResetService;
import com.theroyal.common.api.ApiResponse;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import com.theroyal.security.PublicEndpoint;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.Map;
import org.springframework.http.CacheControl;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Authentication endpoints (docs/07 §2.1). Called by the Next.js BFF, never by the browser. */
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {

  private final AuthService authService;
  private final PasswordResetService passwordReset;
  private final ClientInfoResolver clientInfo;

  public AuthController(
      AuthService authService, PasswordResetService passwordReset, ClientInfoResolver clientInfo) {
    this.authService = authService;
    this.passwordReset = passwordReset;
    this.clientInfo = clientInfo;
  }

  @PublicEndpoint
  @PostMapping("/login")
  public ResponseEntity<ApiResponse<TokenResponse>> login(
      @Valid @RequestBody LoginRequest body, HttpServletRequest request) {
    return noStore(
        authService.login(body.username(), body.password(), clientInfo.resolve(request)));
  }

  @PublicEndpoint
  @PostMapping("/refresh")
  public ResponseEntity<ApiResponse<TokenResponse>> refresh(
      @Valid @RequestBody RefreshRequest body, HttpServletRequest request) {
    return noStore(authService.refresh(body.refreshToken(), clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('AUTH_SELF')")
  @PostMapping("/logout")
  public ApiResponse<Void> logout(
      @AuthenticationPrincipal AuthenticatedUser me,
      @Valid @RequestBody(required = false) LogoutRequest body,
      HttpServletRequest request) {
    authService.logout(me, body == null ? null : body.refreshToken(), clientInfo.resolve(request));
    return ApiResponse.ok(null);
  }

  @PreAuthorize("hasAuthority('AUTH_SELF')")
  @PostMapping("/change-password")
  public ResponseEntity<ApiResponse<TokenResponse>> changePassword(
      @AuthenticationPrincipal AuthenticatedUser me,
      @Valid @RequestBody ChangePasswordRequest body,
      HttpServletRequest request) {
    return noStore(
        authService.changePassword(
            me, body.currentPassword(), body.newPassword(), clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('AUTH_SELF')")
  @GetMapping("/me")
  public ApiResponse<CurrentUserResponse> me(@AuthenticationPrincipal AuthenticatedUser me) {
    return ApiResponse.ok(authService.me(me));
  }

  @PreAuthorize("hasAuthority('AUTH_SELF')")
  @PostMapping("/logout-others")
  public ResponseEntity<ApiResponse<TokenResponse>> logoutOthers(
      @AuthenticationPrincipal AuthenticatedUser me,
      @Valid @RequestBody RefreshRequest body,
      HttpServletRequest request) {
    return noStore(authService.logoutOthers(me, body.refreshToken(), clientInfo.resolve(request)));
  }

  /** Emergency sign-out of every user (A-29 security). */
  @PreAuthorize("hasAuthority('SETTINGS_MANAGE')")
  @PostMapping("/revoke-all")
  public ApiResponse<Map<String, Integer>> revokeAll(
      @AuthenticationPrincipal AuthenticatedUser me, HttpServletRequest request) {
    return ApiResponse.ok(
        Map.of("usersSignedOut", authService.revokeAllSessions(me, clientInfo.resolve(request))));
  }

  @PublicEndpoint
  @PostMapping("/reset-token/validate")
  public ApiResponse<ResetTokenStatus> validateResetToken(
      @Valid @RequestBody ResetTokenRequest body, HttpServletRequest request) {
    return ApiResponse.ok(passwordReset.check(body.token(), clientInfo.resolve(request)));
  }

  @PublicEndpoint
  @PostMapping("/reset-password")
  public ApiResponse<Void> resetPassword(
      @Valid @RequestBody ResetPasswordRequest body, HttpServletRequest request) {
    passwordReset.reset(body.token(), body.newPassword(), clientInfo.resolve(request));
    return ApiResponse.ok(null);
  }

  private static <T> ResponseEntity<ApiResponse<T>> noStore(T body) {
    return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(ApiResponse.ok(body));
  }
}
