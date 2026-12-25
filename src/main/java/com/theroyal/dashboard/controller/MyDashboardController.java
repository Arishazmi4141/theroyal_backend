package com.theroyal.dashboard.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.dashboard.dto.MyCollections;
import com.theroyal.dashboard.dto.MySummary;
import com.theroyal.dashboard.service.Granularity;
import com.theroyal.dashboard.service.MyDashboardService;
import com.theroyal.security.AuthenticatedUser;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The caller's own dashboard (E-01), {@code DASHBOARD_SELF_VIEW}; scope from the token only. */
@RestController
@RequestMapping("/api/v1/dashboard/me")
public class MyDashboardController {

  private static final String VIEW = "hasAuthority('DASHBOARD_SELF_VIEW')";

  private final MyDashboardService dashboard;

  public MyDashboardController(MyDashboardService dashboard) {
    this.dashboard = dashboard;
  }

  @PreAuthorize(VIEW)
  @GetMapping("/summary")
  public ApiResponse<MySummary> summary(@AuthenticationPrincipal AuthenticatedUser me) {
    return ApiResponse.ok(dashboard.summary(me));
  }

  /** The day, week, month or year containing {@code date} (default today). */
  @PreAuthorize(VIEW)
  @GetMapping("/charts/collections")
  public ApiResponse<MyCollections> collections(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestParam(required = false) String granularity,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate date) {
    return ApiResponse.ok(
        dashboard.collections(
            me,
            DashboardParams.parse(Granularity.class, granularity, "granularity", Granularity.DAY),
            date));
  }
}
