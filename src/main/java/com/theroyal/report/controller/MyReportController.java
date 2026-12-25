package com.theroyal.report.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.dashboard.controller.DashboardParams;
import com.theroyal.dashboard.service.Granularity;
import com.theroyal.report.dto.ReportPage;
import com.theroyal.report.dto.ReportView;
import com.theroyal.report.model.ExportFormat;
import com.theroyal.report.service.ReportService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The caller's own collection reports (E-09..E-12): the day, week, month or year containing {@code
 * date}. Scope comes from the token only.
 */
@RestController
@RequestMapping("/api/v1/me/reports")
public class MyReportController {

  private final ReportService reports;
  private final ClientInfoResolver clientInfo;

  public MyReportController(ReportService reports, ClientInfoResolver clientInfo) {
    this.reports = reports;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize("hasAuthority('REPORT_SELF_VIEW')")
  @GetMapping("/collections")
  public ApiResponse<ReportView> collections(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestParam(required = false) String granularity,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    ReportPage result =
        reports.page(reports.mine(me, granularity(granularity), date), page, size, sort);
    return new ApiResponse<>(true, result.view(), result.meta());
  }

  @PreAuthorize("hasAuthority('REPORT_SELF_VIEW') and hasAuthority('REPORT_EXPORT')")
  @GetMapping("/collections/export")
  public ResponseEntity<byte[]> export(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestParam String format,
      @RequestParam(required = false) String granularity,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date,
      @RequestParam(required = false) String sort,
      HttpServletRequest request) {
    ExportFormat exportFormat = DashboardParams.parse(ExportFormat.class, format, "format", null);
    return ReportController.download(
        reports.exportMine(
            me, granularity(granularity), date, exportFormat, sort, clientInfo.resolve(request)));
  }

  private static Granularity granularity(String value) {
    return DashboardParams.parse(Granularity.class, value, "granularity", Granularity.DAY);
  }
}
