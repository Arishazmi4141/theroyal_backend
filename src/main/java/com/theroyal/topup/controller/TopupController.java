package com.theroyal.topup.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import com.theroyal.topup.dto.TopupDecisionRequest;
import com.theroyal.topup.dto.TopupPreview;
import com.theroyal.topup.dto.TopupRequest;
import com.theroyal.topup.dto.TopupResponse;
import com.theroyal.topup.dto.TopupTermsRequest;
import com.theroyal.topup.entity.TopupStatus;
import com.theroyal.topup.service.TopupService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Sort;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Top-ups (docs/07 §2.7, A-21; collectors request only, Q-28). */
@RestController
@RequestMapping("/api/v1")
public class TopupController {

  static final Map<String, String> SORT_FIELDS =
      Map.of("requestedAt", "requestedAt", "status", "status");

  private final TopupService topups;
  private final ClientInfoResolver clientInfo;

  public TopupController(TopupService topups, ClientInfoResolver clientInfo) {
    this.topups = topups;
    this.clientInfo = clientInfo;
  }

  /** An admin, or the collector of an assigned daily loan, asks for a top-up. */
  @PreAuthorize("hasAuthority('TOPUP_REQUEST')")
  @PostMapping("/loans/{loanNumber}/topups")
  @ResponseStatus(HttpStatus.CREATED)
  public ApiResponse<TopupResponse> request(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      @Valid @RequestBody TopupRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(topups.request(loanNumber, body, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('TOPUP_APPROVE')")
  @GetMapping("/topups")
  public ApiResponse<List<TopupResponse>> list(
      @RequestParam(required = false) TopupStatus status,
      @RequestParam(required = false) String loan,
      @RequestParam(required = false) UUID customerId,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    return ApiResponse.page(
        topups.list(
            status,
            loan,
            customerId,
            Paging.of(
                page,
                size,
                sort,
                SORT_FIELDS,
                Sort.by(Sort.Order.desc("requestedAt"), Sort.Order.desc("id")))));
  }

  @PreAuthorize("hasAuthority('TOPUP_APPROVE')")
  @GetMapping("/topups/{id}")
  public ApiResponse<TopupResponse> get(@PathVariable UUID id) {
    return ApiResponse.ok(topups.get(id));
  }

  /** The effect of the given terms (defaults for anything left out); nothing is saved. */
  @PreAuthorize("hasAuthority('TOPUP_APPROVE')")
  @PostMapping("/topups/{id}/preview")
  public ApiResponse<TopupPreview> preview(
      @PathVariable UUID id, @Valid @RequestBody(required = false) TopupTermsRequest body) {
    return ApiResponse.ok(topups.preview(id, body));
  }

  /**
   * Approves and disburses with the given terms. {@code Idempotency-Key} is required; every warning
   * of the preview must be acknowledged.
   */
  @PreAuthorize("hasAuthority('TOPUP_APPROVE')")
  @PostMapping("/topups/{id}/approve")
  public ResponseEntity<ApiResponse<Object>> approve(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody TopupTermsRequest body,
      HttpServletRequest request) {
    IdempotencyService.Result result =
        topups.approve(id, body, idempotencyKey, me, clientInfo.resolve(request));
    return ResponseEntity.ok()
        .header("Idempotent-Replayed", Boolean.toString(result.replayed()))
        .body(ApiResponse.ok(result.body()));
  }

  @PreAuthorize("hasAuthority('TOPUP_APPROVE')")
  @PostMapping("/topups/{id}/reject")
  public ApiResponse<TopupResponse> reject(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @Valid @RequestBody TopupDecisionRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(topups.reject(id, body, me, clientInfo.resolve(request)));
  }
}
