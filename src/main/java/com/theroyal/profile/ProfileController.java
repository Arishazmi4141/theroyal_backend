package com.theroyal.profile;

import com.theroyal.auth.dto.CurrentUserResponse;
import com.theroyal.auth.service.AuthService;
import com.theroyal.common.api.ApiResponse;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1/me")
public class ProfileController {

  private final ProfileService profiles;
  private final AuthService auth;
  private final ClientInfoResolver clientInfo;

  public ProfileController(
      ProfileService profiles, AuthService auth, ClientInfoResolver clientInfo) {
    this.profiles = profiles;
    this.auth = auth;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize("hasAuthority('AUTH_SELF')")
  @PutMapping("/profile")
  public ApiResponse<CurrentUserResponse> update(
      @AuthenticationPrincipal AuthenticatedUser me,
      @Valid @RequestBody UpdateProfileRequest body,
      HttpServletRequest request) {
    profiles.update(me, body, clientInfo.resolve(request));
    return ApiResponse.ok(auth.me(me));
  }
}
