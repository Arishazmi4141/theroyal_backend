package com.theroyal.loan.daily;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** Daily loan creation (docs/07 §2.5, A-09). */
@RestController
@RequestMapping("/api/v1/loans/daily")
public class DailyLoanController {

  private final DailyLoanService loans;
  private final ClientInfoResolver clientInfo;

  public DailyLoanController(DailyLoanService loans, ClientInfoResolver clientInfo) {
    this.loans = loans;
    this.clientInfo = clientInfo;
  }

  /** Computes terms, schedule and warnings without saving anything. */
  @PreAuthorize("hasAuthority('LOAN_DAILY_MANAGE')")
  @PostMapping("/preview")
  public ApiResponse<DailyLoanPreview> preview(@Valid @RequestBody DailyLoanRequest body) {
    return ApiResponse.ok(loans.preview(body));
  }

  /**
   * Creates and disburses the loan. {@code Idempotency-Key} is required: a retry with the same key
   * and body returns the first response (header {@code Idempotent-Replayed: true}).
   */
  @PreAuthorize("hasAuthority('LOAN_DAILY_MANAGE')")
  @PostMapping
  public ResponseEntity<ApiResponse<Object>> create(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody DailyLoanRequest body,
      HttpServletRequest request) {
    IdempotencyService.Result result =
        loans.create(body, idempotencyKey, me, clientInfo.resolve(request));
    return ResponseEntity.status(HttpStatus.CREATED)
        .header("Idempotent-Replayed", Boolean.toString(result.replayed()))
        .body(ApiResponse.ok(result.body()));
  }
}
