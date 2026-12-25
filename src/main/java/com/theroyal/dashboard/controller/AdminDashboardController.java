package com.theroyal.dashboard.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.dashboard.dto.AdminSummary;
import com.theroyal.dashboard.service.AdminDashboardService;
import com.theroyal.dashboard.service.Granularity;
import com.theroyal.dashboard.service.PerformanceService;
import com.theroyal.dashboard.service.Periods;
import com.theroyal.loan.calculation.LoanType;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Admin dashboard (A-01, docs/07 §2.9), {@code DASHBOARD_ADMIN_VIEW}. */
@RestController
@RequestMapping("/api/v1/dashboard/admin")
public class AdminDashboardController {

  private static final String VIEW = "hasAuthority('DASHBOARD_ADMIN_VIEW')";

  private final AdminDashboardService dashboard;
  private final PerformanceService performance;
  private final BusinessTime time;

  public AdminDashboardController(
      AdminDashboardService dashboard, PerformanceService performance, BusinessTime time) {
    this.dashboard = dashboard;
    this.performance = performance;
    this.time = time;
  }

  /** Default period: this month so far. */
  @PreAuthorize(VIEW)
  @GetMapping("/summary")
  public ApiResponse<AdminSummary> summary(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) String loanType) {
    return ApiResponse.ok(
        dashboard.summary(
            from, to, DashboardParams.parse(LoanType.class, loanType, "loanType", null)));
  }

  /**
   * {@code chart}: collections, disbursements, recovery, outstanding, profit or employees (the last
   * ignores granularity and loan type: collectors handle daily loans only).
   */
  @PreAuthorize(VIEW)
  @GetMapping("/charts/{chart}")
  public ApiResponse<Object> chart(
      @PathVariable String chart,
      @RequestParam(required = false) String granularity,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) String loanType) {
    if ("employees".equalsIgnoreCase(chart)) {
      LocalDate[] range = Periods.resolve(from, to, time.today());
      return ApiResponse.ok(performance.performance(range[0], range[1]));
    }
    return ApiResponse.ok(
        dashboard.chart(
            DashboardParams.parse(AdminDashboardService.Chart.class, chart, "chart", null),
            DashboardParams.parse(Granularity.class, granularity, "granularity", Granularity.DAY),
            from,
            to,
            DashboardParams.parse(LoanType.class, loanType, "loanType", null)));
  }
}
