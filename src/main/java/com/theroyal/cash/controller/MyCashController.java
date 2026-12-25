package com.theroyal.cash.controller;

import com.theroyal.cash.dto.MyCashResponse;
import com.theroyal.cash.service.CashQueryService;
import com.theroyal.common.api.ApiResponse;
import com.theroyal.security.AuthenticatedUser;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** A collector's own cash-in-hand; scope comes from the token only (CLAUDE.md §12). */
@RestController
@RequestMapping("/api/v1/me")
public class MyCashController {

  private final CashQueryService queries;

  public MyCashController(CashQueryService queries) {
    this.queries = queries;
  }

  @PreAuthorize("hasAuthority('CASH_SELF_VIEW')")
  @GetMapping("/cash")
  public ApiResponse<MyCashResponse> mine(@AuthenticationPrincipal AuthenticatedUser me) {
    return ApiResponse.ok(queries.mine(me));
  }
}
