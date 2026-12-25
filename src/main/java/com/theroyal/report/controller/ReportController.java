package com.theroyal.report.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.dashboard.controller.DashboardParams;
import com.theroyal.dashboard.service.Granularity;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.report.dto.ExportFile;
import com.theroyal.report.dto.ReportPage;
import com.theroyal.report.dto.ReportView;
import com.theroyal.report.model.ExportFormat;
import com.theroyal.report.model.ReportParams;
import com.theroyal.report.model.ReportType;
import com.theroyal.report.service.ReportService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Business reports (A-25, A-26): one page for the screen, or the whole report as PDF/Excel. */
@RestController
@RequestMapping("/api/v1/reports")
public class ReportController {

  private static final String VIEW = "hasAuthority('REPORT_BUSINESS_VIEW')";
  private static final String EXPORT =
      "hasAuthority('REPORT_BUSINESS_VIEW') and hasAuthority('REPORT_EXPORT')";

  private final ReportService reports;
  private final ClientInfoResolver clientInfo;

  public ReportController(ReportService reports, ClientInfoResolver clientInfo) {
    this.reports = reports;
    this.clientInfo = clientInfo;
  }

  /**
   * {@code type}: collections, employee-collections, customer-outstanding, active-loans,
   * closed-loans, overdue-loans, disbursements, renewals, topups, profit-loss, cash-flow.
   */
  @PreAuthorize(VIEW)
  @GetMapping("/{type}")
  public ApiResponse<ReportView> view(
      @PathVariable String type,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) String granularity,
      @RequestParam(required = false) String loanType,
      @RequestParam(required = false) UUID employeeId,
      @RequestParam(required = false) String status,
      @RequestParam(required = false) String delinquency,
      @RequestParam(required = false) String account,
      @RequestParam(defaultValue = "false") boolean compare,
      @RequestParam(defaultValue = "0") int page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    ReportParams params =
        params(from, to, granularity, loanType, employeeId, status, delinquency, account, compare);
    ReportPage result =
        reports.page(reports.build(ReportType.business(type), params), page, size, sort);
    return new ApiResponse<>(true, result.view(), result.meta());
  }

  /** The whole report as {@code format=pdf|xlsx}, in the same order as the screen's sort. */
  @PreAuthorize(EXPORT)
  @GetMapping("/{type}/export")
  public ResponseEntity<byte[]> export(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String type,
      @RequestParam String format,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) String granularity,
      @RequestParam(required = false) String loanType,
      @RequestParam(required = false) UUID employeeId,
      @RequestParam(required = false) String status,
      @RequestParam(required = false) String delinquency,
      @RequestParam(required = false) String account,
      @RequestParam(defaultValue = "false") boolean compare,
      @RequestParam(required = false) String sort,
      HttpServletRequest request) {
    ReportType reportType = ReportType.business(type);
    ExportFormat exportFormat = DashboardParams.parse(ExportFormat.class, format, "format", null);
    ReportParams params =
        params(from, to, granularity, loanType, employeeId, status, delinquency, account, compare);
    return download(
        reports.export(reportType, params, exportFormat, sort, me, clientInfo.resolve(request)));
  }

  static ResponseEntity<byte[]> download(ExportFile file) {
    return ResponseEntity.ok()
        .contentType(MediaType.parseMediaType(file.contentType()))
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.attachment().filename(file.fileName()).build().toString())
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(file.bytes());
  }

  private static ReportParams params(
      LocalDate from,
      LocalDate to,
      String granularity,
      String loanType,
      UUID employeeId,
      String status,
      String delinquency,
      String account,
      boolean compare) {
    return new ReportParams(
        from,
        to,
        DashboardParams.parse(Granularity.class, granularity, "granularity", null),
        DashboardParams.parse(LoanType.class, loanType, "loanType", null),
        employeeId,
        status,
        delinquency,
        account,
        compare);
  }
}
