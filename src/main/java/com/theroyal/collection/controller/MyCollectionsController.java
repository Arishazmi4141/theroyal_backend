package com.theroyal.collection.controller;

import com.theroyal.collection.dto.MyRequestsResponse;
import com.theroyal.collection.dto.PendingResponse;
import com.theroyal.collection.dto.ReceiptListItem;
import com.theroyal.collection.dto.TodayResponse;
import com.theroyal.collection.entity.PaymentMethod;
import com.theroyal.collection.service.CollectionQueryService;
import com.theroyal.collection.service.ReversalService;
import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.topup.service.TopupService;
import java.time.LocalDate;
import java.util.List;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The collector's own lists; scope comes from the token only (CLAUDE.md §12). */
@RestController
@RequestMapping("/api/v1/me")
public class MyCollectionsController {

  private final CollectionQueryService queries;
  private final ReversalService reversals;
  private final TopupService topups;

  public MyCollectionsController(
      CollectionQueryService queries, ReversalService reversals, TopupService topups) {
    this.topups = topups;
    this.queries = queries;
    this.reversals = reversals;
  }

  /** E-05: due today plus arrears, and what was received today. */
  @PreAuthorize("hasAuthority('COLLECTION_RECORD_ASSIGNED')")
  @GetMapping("/collections/today")
  public ApiResponse<TodayResponse> today(@AuthenticationPrincipal AuthenticatedUser me) {
    return ApiResponse.ok(queries.today(me));
  }

  /** E-07: everyone with arrears. */
  @PreAuthorize("hasAuthority('COLLECTION_RECORD_ASSIGNED')")
  @GetMapping("/collections/pending")
  public ApiResponse<PendingResponse> pending(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestParam(required = false) String only,
      @RequestParam(required = false) String sort) {
    return ApiResponse.ok(queries.pending(me, only, sort));
  }

  /** E-08: own receipts, newest first. Without dates: today. */
  @PreAuthorize("hasAuthority('COLLECTION_VIEW_OWN')")
  @GetMapping("/collections")
  public ApiResponse<List<ReceiptListItem>> history(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) CollectionQueryService.Preset preset,
      @RequestParam(required = false) PaymentMethod method,
      @RequestParam(required = false) String q,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size) {
    return ApiResponse.page(
        queries.mine(
            from,
            to,
            preset,
            method,
            q,
            Paging.of(
                page,
                size,
                null,
                CollectionQueryService.SORT_FIELDS,
                Sort.by(Sort.Order.desc("postedAt"), Sort.Order.desc("id"))),
            me));
  }

  /** E-15: the caller's top-up and reversal requests. */
  @PreAuthorize("hasAnyAuthority('COLLECTION_REVERSAL_REQUEST', 'TOPUP_REQUEST')")
  @GetMapping("/requests")
  public ApiResponse<MyRequestsResponse> requests(@AuthenticationPrincipal AuthenticatedUser me) {
    return ApiResponse.ok(new MyRequestsResponse(topups.mine(me), reversals.mine(me)));
  }
}
