package com.theroyal.settings.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import com.theroyal.settings.dto.SettingResponse;
import com.theroyal.settings.dto.UpdateSettingRequest;
import com.theroyal.settings.service.SettingsService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** System settings (docs/07 §2.4, A-29): admin. */
@RestController
@RequestMapping("/api/v1/settings")
public class SettingsController {

  private final SettingsService settings;
  private final ClientInfoResolver clientInfo;

  public SettingsController(SettingsService settings, ClientInfoResolver clientInfo) {
    this.settings = settings;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize("hasAuthority('SETTINGS_MANAGE')")
  @GetMapping
  public ApiResponse<List<SettingResponse>> list() {
    return ApiResponse.ok(settings.list());
  }

  @PreAuthorize("hasAuthority('SETTINGS_MANAGE')")
  @GetMapping("/{key}")
  public ApiResponse<SettingResponse> get(@PathVariable String key) {
    return ApiResponse.ok(settings.get(key));
  }

  @PreAuthorize("hasAuthority('SETTINGS_MANAGE')")
  @PutMapping("/{key}")
  public ApiResponse<SettingResponse> update(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String key,
      @Valid @RequestBody UpdateSettingRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(settings.update(key, body, me, clientInfo.resolve(request)));
  }
}
