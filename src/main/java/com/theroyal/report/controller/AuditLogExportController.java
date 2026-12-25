package com.theroyal.report.controller;

import com.theroyal.audit.service.AuditFilters;
import com.theroyal.dashboard.controller.DashboardParams;
import com.theroyal.report.model.ExportFormat;
import com.theroyal.report.service.ReportService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code GET /audit-logs/export?format=pdf|xlsx} with the list's filters (A-27). At most 10,000
 * rows ({@code 422 REPORT_TOO_LARGE}), 10 exports a minute per user, each one audited.
 */
@RestController
public class AuditLogExportController {

  private final ReportService reports;
  private final ClientInfoResolver clientInfo;

  public AuditLogExportController(ReportService reports, ClientInfoResolver clientInfo) {
    this.reports = reports;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize("hasAuthority('AUDIT_VIEW') and hasAuthority('REPORT_EXPORT')")
  @GetMapping("/api/v1/audit-logs/export")
  public ResponseEntity<byte[]> export(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestParam String format,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) UUID actor,
      @RequestParam(required = false) String actorRole,
      @RequestParam(required = false) List<String> action,
      @RequestParam(required = false) String group,
      @RequestParam(required = false) String entityType,
      @RequestParam(required = false) String entityId,
      @RequestParam(required = false) String q,
      HttpServletRequest request) {
    ExportFormat exportFormat = DashboardParams.parse(ExportFormat.class, format, "format", null);
    return ReportController.download(
        reports.exportAuditLog(
            AuditFilters.parse(from, to, actor, actorRole, action, group, entityType, entityId, q),
            exportFormat,
            me,
            clientInfo.resolve(request)));
  }
}
