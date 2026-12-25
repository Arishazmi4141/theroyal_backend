package com.theroyal.dashboard.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.dashboard.dto.EmployeePerformance;
import com.theroyal.dashboard.service.PerformanceService;
import com.theroyal.dashboard.service.Periods;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** All collectors' target vs collected (A-01 "Employees today", A-05). */
@RestController
@RequestMapping("/api/v1/employees/performance")
public class EmployeePerformanceController {

  private final PerformanceService performance;
  private final BusinessTime time;

  public EmployeePerformanceController(PerformanceService performance, BusinessTime time) {
    this.performance = performance;
    this.time = time;
  }

  /** One day ({@code date}, default today) or a period ({@code from}..{@code to}). */
  @PreAuthorize("hasAuthority('EMPLOYEE_PERFORMANCE_VIEW')")
  @GetMapping
  public ApiResponse<EmployeePerformance> performance(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
    LocalDate today = time.today();
    LocalDate[] range =
        from == null && to == null
            ? Periods.resolve(date == null ? today : date, date == null ? today : date, today)
            : Periods.resolve(from, to, today);
    return ApiResponse.ok(performance.performance(range[0], range[1]));
  }
}
