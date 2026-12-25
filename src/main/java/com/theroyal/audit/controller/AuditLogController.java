package com.theroyal.audit.controller;

import com.theroyal.audit.AuditCatalogue;
import com.theroyal.audit.dto.AuditLogDetail;
import com.theroyal.audit.dto.AuditLogItem;
import com.theroyal.audit.service.AuditFilters;
import com.theroyal.audit.service.AuditQueryService;
import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The audit log (A-27, docs/07 §2.11): read-only, {@code AUDIT_VIEW}. Exports are served by the
 * report module ({@code GET /audit-logs/export}), which rate-limits and audits them.
 */
@RestController
@RequestMapping("/api/v1/audit-logs")
public class AuditLogController {

  private static final String VIEW = "hasAuthority('AUDIT_VIEW')";

  private final AuditQueryService audit;

  public AuditLogController(AuditQueryService audit) {
    this.audit = audit;
  }

  @PreAuthorize(VIEW)
  @GetMapping
  public ApiResponse<List<AuditLogItem>> list(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) UUID actor,
      @RequestParam(required = false) String actorRole,
      @RequestParam(required = false) List<String> action,
      @RequestParam(required = false) String group,
      @RequestParam(required = false) String entityType,
      @RequestParam(required = false) String entityId,
      @RequestParam(required = false) String q,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    return ApiResponse.page(
        audit.list(
            AuditFilters.parse(from, to, actor, actorRole, action, group, entityType, entityId, q),
            Paging.of(page, size, sort, AuditQueryService.SORTS, Sort.unsorted())));
  }

  /** Action groups and labels for the filter. */
  @PreAuthorize(VIEW)
  @GetMapping("/actions")
  public ApiResponse<List<AuditCatalogue.GroupInfo>> actions() {
    return ApiResponse.ok(AuditCatalogue.groups());
  }

  @PreAuthorize(VIEW)
  @GetMapping("/{id}")
  public ApiResponse<AuditLogDetail> get(@PathVariable UUID id) {
    return ApiResponse.ok(audit.get(id));
  }
}
