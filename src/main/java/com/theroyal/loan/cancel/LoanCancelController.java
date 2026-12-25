package com.theroyal.loan.cancel;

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
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Cancelling a loan entered by mistake (OD-7, docs/07 §2.5), admin only. */
@RestController
@RequestMapping("/api/v1/loans/{loanNumber}")
public class LoanCancelController {

  /** The permission for the loan's own type is checked in the service (D-105). */
  private static final String MANAGE =
      "hasAnyAuthority('LOAN_DAILY_MANAGE', 'LOAN_WEEKLY_ALL', 'LOAN_MONTHLY_ALL')";

  private final LoanCancellationService cancellations;
  private final ClientInfoResolver clientInfo;

  public LoanCancelController(
      LoanCancellationService cancellations, ClientInfoResolver clientInfo) {
    this.cancellations = cancellations;
    this.clientInfo = clientInfo;
  }

  /** Whether the loan can be cancelled, and the reversal it would post. */
  @PreAuthorize(MANAGE)
  @GetMapping("/cancel-preview")
  public ApiResponse<CancelPreview> preview(
      @AuthenticationPrincipal AuthenticatedUser me, @PathVariable String loanNumber) {
    return ApiResponse.ok(cancellations.preview(loanNumber, me));
  }

  /** Cancels the loan and reverses its disbursement. {@code Idempotency-Key} required. */
  @PreAuthorize(MANAGE)
  @PostMapping("/cancel")
  public ResponseEntity<ApiResponse<Object>> cancel(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody CancelRequest body,
      HttpServletRequest request) {
    IdempotencyService.Result result =
        cancellations.cancel(loanNumber, body, idempotencyKey, me, clientInfo.resolve(request));
    return ResponseEntity.ok()
        .header("Idempotent-Replayed", Boolean.toString(result.replayed()))
        .body(ApiResponse.ok(result.body()));
  }
}
