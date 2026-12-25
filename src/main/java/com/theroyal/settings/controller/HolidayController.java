package com.theroyal.settings.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import com.theroyal.settings.dto.HolidayRequest;
import com.theroyal.settings.dto.HolidayResponse;
import com.theroyal.settings.service.HolidayService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Holiday calendar (docs/07 §2.4, A-29): admin. */
@RestController
@RequestMapping("/api/v1/holidays")
public class HolidayController {

  private final HolidayService holidays;
  private final ClientInfoResolver clientInfo;

  public HolidayController(HolidayService holidays, ClientInfoResolver clientInfo) {
    this.holidays = holidays;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize("hasAuthority('SETTINGS_MANAGE')")
  @GetMapping
  public ApiResponse<List<HolidayResponse>> list(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
    return ApiResponse.ok(holidays.list(from, to));
  }

  @PreAuthorize("hasAuthority('SETTINGS_MANAGE')")
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public ApiResponse<HolidayResponse> add(
      @AuthenticationPrincipal AuthenticatedUser me,
      @Valid @RequestBody HolidayRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(holidays.add(body, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('SETTINGS_MANAGE')")
  @DeleteMapping("/{id}")
  @ResponseStatus(HttpStatus.NO_CONTENT)
  public void remove(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      HttpServletRequest request) {
    holidays.remove(id, me, clientInfo.resolve(request));
  }
}
