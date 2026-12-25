package com.theroyal.loan.reschedule;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Reschedule / extension of a loan (docs/07 §2.5, A-10) and "reschedule for holiday" (docs/07 §2.4,
 * A-29), admin only.
 */
@RestController
@RequestMapping("/api/v1")
public class RescheduleController {

  private static final String MANAGE = "hasAnyAuthority('LOAN_DAILY_MANAGE', 'LOAN_WEEKLY_ALL')";

  /** A holiday can fall on loans of every type. */
  private static final String HOLIDAY =
      "hasAuthority('SETTINGS_MANAGE') and hasAuthority('LOAN_DAILY_MANAGE')"
          + " and hasAuthority('LOAN_WEEKLY_ALL') and hasAuthority('LOAN_MONTHLY_ALL')";

  private final RescheduleService reschedules;
  private final HolidayRescheduleService holidayReschedules;
  private final ClientInfoResolver clientInfo;

  public RescheduleController(
      RescheduleService reschedules,
      HolidayRescheduleService holidayReschedules,
      ClientInfoResolver clientInfo) {
    this.reschedules = reschedules;
    this.holidayReschedules = holidayReschedules;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize(MANAGE)
  @PostMapping("/loans/{loanNumber}/reschedule/preview")
  public ApiResponse<ReschedulePreview> preview(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      @Valid @RequestBody(required = false) RescheduleRequest body) {
    return ApiResponse.ok(reschedules.preview(loanNumber, body, me));
  }

  /** Applies the reschedule. {@code Idempotency-Key} required. */
  @PreAuthorize(MANAGE)
  @PostMapping("/loans/{loanNumber}/reschedule")
  public ResponseEntity<ApiResponse<Object>> reschedule(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody RescheduleRequest body,
      HttpServletRequest request) {
    IdempotencyService.Result result =
        reschedules.reschedule(loanNumber, body, idempotencyKey, me, clientInfo.resolve(request));
    return ResponseEntity.ok()
        .header("Idempotent-Replayed", Boolean.toString(result.replayed()))
        .body(ApiResponse.ok(result.body()));
  }

  /** The loans with an open installment on the holiday, and how each would move. */
  @PreAuthorize(HOLIDAY)
  @PostMapping("/holidays/{id}/reschedule-preview")
  public ApiResponse<HolidayReschedule> holidayPreview(@PathVariable UUID id) {
    return ApiResponse.ok(holidayReschedules.preview(id));
  }

  /** Moves them; running it again moves nothing. */
  @PreAuthorize(HOLIDAY)
  @PostMapping("/holidays/{id}/reschedule")
  public ApiResponse<HolidayReschedule> holidayReschedule(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @Valid @RequestBody(required = false) HolidayRescheduleRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(holidayReschedules.apply(id, body, me, clientInfo.resolve(request)));
  }
}
