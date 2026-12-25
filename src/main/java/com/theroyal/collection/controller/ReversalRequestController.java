package com.theroyal.collection.controller;

import com.theroyal.collection.dto.DecisionRequest;
import com.theroyal.collection.dto.ReversalRequestResponse;
import com.theroyal.collection.entity.RequestStatus;
import com.theroyal.collection.service.ReversalService;
import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Sort;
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

/** The admin queue of reversal requests (A-13, Q-27). */
@RestController
@RequestMapping("/api/v1/reversal-requests")
public class ReversalRequestController {

  private final ReversalService reversals;
  private final ClientInfoResolver clientInfo;

  public ReversalRequestController(ReversalService reversals, ClientInfoResolver clientInfo) {
    this.reversals = reversals;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize("hasAuthority('COLLECTION_REVERSE')")
  @GetMapping
  public ApiResponse<List<ReversalRequestResponse>> list(
      @RequestParam(required = false) RequestStatus status,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size) {
    return ApiResponse.page(
        reversals.list(
            status,
            Paging.of(page, size, null, Map.of(), Sort.by(Sort.Order.desc("requestedAt")))));
  }

  /** Approving reverses the receipt, so the key is required. */
  @PreAuthorize("hasAuthority('COLLECTION_REVERSE')")
  @PostMapping("/{id}/approve")
  public ResponseEntity<ApiResponse<Object>> approve(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody(required = false) DecisionRequest body,
      HttpServletRequest request) {
    return CollectionController.created(
        reversals.approve(id, body, idempotencyKey, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('COLLECTION_REVERSE')")
  @PostMapping("/{id}/reject")
  public ApiResponse<ReversalRequestResponse> reject(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @Valid @RequestBody DecisionRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(reversals.reject(id, body, me, clientInfo.resolve(request)));
  }
}
