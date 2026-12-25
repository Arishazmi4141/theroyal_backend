package com.theroyal.loan.monthly;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.loan.dto.TermLoanPreview;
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

/** Monthly loan creation (docs/07 §2.5, A-16). Admin only. */
@RestController
@RequestMapping("/api/v1/loans/monthly")
public class MonthlyLoanController {

  private final MonthlyLoanService loans;
  private final ClientInfoResolver clientInfo;

  public MonthlyLoanController(MonthlyLoanService loans, ClientInfoResolver clientInfo) {
    this.loans = loans;
    this.clientInfo = clientInfo;
  }

  /** Computes terms, schedule (with holiday shifts) and warnings without saving anything. */
  @PreAuthorize("hasAuthority('LOAN_MONTHLY_ALL')")
  @PostMapping("/preview")
  public ApiResponse<TermLoanPreview> preview(@Valid @RequestBody MonthlyLoanRequest body) {
    return ApiResponse.ok(loans.preview(body));
  }

  /** Creates and disburses the loan; {@code Idempotency-Key} is required. */
  @PreAuthorize("hasAuthority('LOAN_MONTHLY_ALL')")
  @PostMapping
  public ResponseEntity<ApiResponse<Object>> create(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody MonthlyLoanRequest body,
      HttpServletRequest request) {
    IdempotencyService.Result result =
        loans.create(body, idempotencyKey, me, clientInfo.resolve(request));
    return ResponseEntity.status(HttpStatus.CREATED)
        .header("Idempotent-Replayed", Boolean.toString(result.replayed()))
        .body(ApiResponse.ok(result.body()));
  }
}
