package com.theroyal.renewal.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.renewal.dto.RenewalPreview;
import com.theroyal.renewal.dto.RenewalRequest;
import com.theroyal.renewal.dto.RenewalResponse;
import com.theroyal.renewal.entity.RenewalMode;
import com.theroyal.renewal.service.RenewalService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Renewals (docs/07 §2.7, A-20), admin only. */
@RestController
@RequestMapping("/api/v1")
public class RenewalController {

  static final Map<String, String> SORT_FIELDS =
      Map.of("renewalDate", "renewalDate", "createdAt", "createdAt");

  private final RenewalService renewals;
  private final ClientInfoResolver clientInfo;

  public RenewalController(RenewalService renewals, ClientInfoResolver clientInfo) {
    this.renewals = renewals;
    this.clientInfo = clientInfo;
  }

  /** Carried amount, net cash and the new loan's terms; nothing is saved. */
  @PreAuthorize("hasAuthority('RENEWAL_MANAGE')")
  @PostMapping("/loans/{loanNumber}/renewal/preview")
  public ApiResponse<RenewalPreview> preview(
      @PathVariable String loanNumber, @Valid @RequestBody RenewalRequest body) {
    return ApiResponse.ok(renewals.preview(loanNumber, body));
  }

  /**
   * Renews the loan. {@code Idempotency-Key} is required; every warning of the new loan's preview
   * must be acknowledged in its terms.
   */
  @PreAuthorize("hasAuthority('RENEWAL_MANAGE')")
  @PostMapping("/loans/{loanNumber}/renewal")
  public ResponseEntity<ApiResponse<Object>> renew(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody RenewalRequest body,
      HttpServletRequest request) {
    IdempotencyService.Result result =
        renewals.renew(loanNumber, body, idempotencyKey, me, clientInfo.resolve(request));
    return ResponseEntity.status(HttpStatus.CREATED)
        .header("Idempotent-Replayed", Boolean.toString(result.replayed()))
        .body(ApiResponse.ok(result.body()));
  }

  @PreAuthorize("hasAuthority('RENEWAL_MANAGE')")
  @GetMapping("/renewals")
  public ApiResponse<List<RenewalResponse>> list(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) RenewalMode mode,
      @RequestParam(required = false) String loan,
      @RequestParam(required = false) UUID customerId,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    return ApiResponse.page(
        renewals.list(
            from,
            to,
            mode,
            loan,
            customerId,
            Paging.of(
                page,
                size,
                sort,
                SORT_FIELDS,
                Sort.by(Sort.Order.desc("renewalDate"), Sort.Order.desc("id")))));
  }
}
