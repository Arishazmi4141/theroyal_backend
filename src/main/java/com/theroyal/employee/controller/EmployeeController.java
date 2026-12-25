package com.theroyal.employee.controller;

import com.theroyal.assignment.dto.AssignmentResponse;
import com.theroyal.assignment.service.AssignmentService;
import com.theroyal.audit.dto.AuditLogItem;
import com.theroyal.audit.service.AuditQueryService;
import com.theroyal.auth.dto.ResetLinkResponse;
import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.employee.dto.CreateEmployeeRequest;
import com.theroyal.employee.dto.DeactivateEmployeeRequest;
import com.theroyal.employee.dto.EmployeeCreatedResponse;
import com.theroyal.employee.dto.EmployeeListItem;
import com.theroyal.employee.dto.EmployeeResponse;
import com.theroyal.employee.dto.TemporaryPasswordResponse;
import com.theroyal.employee.dto.UpdateEmployeeRequest;
import com.theroyal.employee.dto.UsernameAvailability;
import com.theroyal.employee.entity.EmployeeStatus;
import com.theroyal.employee.service.EmployeeService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Employees (docs/07 §2.2): admin only. */
@RestController
@RequestMapping("/api/v1/employees")
public class EmployeeController {

  private final EmployeeService employees;
  private final AssignmentService assignments;
  private final AuditQueryService audit;
  private final ClientInfoResolver clientInfo;

  public EmployeeController(
      EmployeeService employees,
      AssignmentService assignments,
      AuditQueryService audit,
      ClientInfoResolver clientInfo) {
    this.employees = employees;
    this.assignments = assignments;
    this.audit = audit;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize("hasAuthority('EMPLOYEE_MANAGE')")
  @GetMapping
  public ApiResponse<List<EmployeeListItem>> list(
      @RequestParam(required = false) String q,
      @RequestParam(required = false) EmployeeStatus status,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    return ApiResponse.page(
        employees.list(
            q,
            status,
            Paging.of(page, size, sort, EmployeeService.SORT_FIELDS, Sort.by("employeeCode"))));
  }

  @PreAuthorize("hasAuthority('EMPLOYEE_MANAGE')")
  @GetMapping("/username-available")
  public ApiResponse<UsernameAvailability> usernameAvailable(@RequestParam("u") String username) {
    return ApiResponse.ok(employees.usernameAvailability(username));
  }

  @PreAuthorize("hasAuthority('EMPLOYEE_MANAGE')")
  @PostMapping
  public ResponseEntity<ApiResponse<EmployeeCreatedResponse>> create(
      @AuthenticationPrincipal AuthenticatedUser me,
      @Valid @RequestBody CreateEmployeeRequest body,
      HttpServletRequest request) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .cacheControl(CacheControl.noStore())
        .body(ApiResponse.ok(employees.create(body, me, clientInfo.resolve(request))));
  }

  @PreAuthorize("hasAuthority('EMPLOYEE_MANAGE')")
  @GetMapping("/{id}")
  public ApiResponse<EmployeeResponse> get(@PathVariable UUID id) {
    return ApiResponse.ok(employees.get(id));
  }

  /**
   * The employee's audit timeline (A-07 Activity): what they did, and what was done to their user
   * or employee record (sign-ins, resets, edits). Newest first.
   */
  @PreAuthorize("hasAuthority('EMPLOYEE_MANAGE') and hasAuthority('AUDIT_VIEW')")
  @GetMapping("/{id}/activity")
  public ApiResponse<List<AuditLogItem>> activity(
      @PathVariable UUID id,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size) {
    if (from != null && to != null && from.isAfter(to)) {
      throw ValidationFailedException.of("from", "must not be after to");
    }
    return ApiResponse.page(
        audit.list(
            AuditQueryService.Filter.involving(from, to, employees.auditSubject(id)),
            Paging.of(page, size, null, AuditQueryService.SORTS, Sort.unsorted())));
  }

  @PreAuthorize("hasAuthority('EMPLOYEE_MANAGE')")
  @PutMapping("/{id}")
  public ApiResponse<EmployeeResponse> update(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @Valid @RequestBody UpdateEmployeeRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(employees.update(id, body, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('EMPLOYEE_MANAGE')")
  @PostMapping("/{id}/deactivate")
  public ApiResponse<EmployeeResponse> deactivate(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @Valid @RequestBody(required = false) DeactivateEmployeeRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(employees.deactivate(id, body, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('EMPLOYEE_MANAGE')")
  @PostMapping("/{id}/activate")
  public ApiResponse<EmployeeResponse> activate(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      HttpServletRequest request) {
    return ApiResponse.ok(employees.activate(id, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('EMPLOYEE_MANAGE')")
  @PostMapping("/{id}/reset-password")
  public ResponseEntity<ApiResponse<TemporaryPasswordResponse>> resetPassword(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      HttpServletRequest request) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(ApiResponse.ok(employees.resetPassword(id, me, clientInfo.resolve(request))));
  }

  @PreAuthorize("hasAuthority('EMPLOYEE_MANAGE')")
  @PostMapping("/{id}/reset-link")
  public ResponseEntity<ApiResponse<ResetLinkResponse>> resetLink(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      HttpServletRequest request) {
    return ResponseEntity.ok()
        .cacheControl(CacheControl.noStore())
        .body(ApiResponse.ok(employees.resetLink(id, me, clientInfo.resolve(request))));
  }

  @PreAuthorize("hasAuthority('EMPLOYEE_MANAGE')")
  @GetMapping("/{id}/assignments")
  public ApiResponse<List<AssignmentResponse>> assignments(
      @PathVariable UUID id, @RequestParam(defaultValue = "true") boolean current) {
    return ApiResponse.ok(assignments.employeeAssignments(id, current));
  }
}
