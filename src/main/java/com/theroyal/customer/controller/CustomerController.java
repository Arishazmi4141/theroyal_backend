package com.theroyal.customer.controller;

import com.theroyal.assignment.dto.AssignRequest;
import com.theroyal.assignment.dto.AssignmentResponse;
import com.theroyal.assignment.dto.BulkAssignRequest;
import com.theroyal.assignment.dto.BulkAssignResponse;
import com.theroyal.assignment.service.AssignmentService;
import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.customer.dto.CreateCustomerRequest;
import com.theroyal.customer.dto.CustomerListItem;
import com.theroyal.customer.dto.CustomerResponse;
import com.theroyal.customer.dto.CustomerSummary;
import com.theroyal.customer.dto.DocumentRequest;
import com.theroyal.customer.dto.DocumentResponse;
import com.theroyal.customer.dto.MissedInstallment;
import com.theroyal.customer.dto.UpdateCustomerRequest;
import com.theroyal.customer.entity.CustomerStatus;
import com.theroyal.customer.service.CustomerProfileService;
import com.theroyal.customer.service.CustomerService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Customers and collector assignments (docs/07 §2.3, §2.13): admin. */
@RestController
@RequestMapping("/api/v1")
public class CustomerController {

  private static final String PROFILE =
      "hasAuthority('CUSTOMER_VIEW_ALL')"
          + " and hasAnyAuthority('LOAN_DAILY_VIEW_ALL', 'LOAN_WEEKLY_ALL', 'LOAN_MONTHLY_ALL')";

  private final CustomerService customers;
  private final CustomerProfileService profile;
  private final AssignmentService assignments;
  private final ClientInfoResolver clientInfo;

  public CustomerController(
      CustomerService customers,
      CustomerProfileService profile,
      AssignmentService assignments,
      ClientInfoResolver clientInfo) {
    this.customers = customers;
    this.profile = profile;
    this.assignments = assignments;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize("hasAuthority('CUSTOMER_VIEW_ALL')")
  @GetMapping("/customers")
  public ApiResponse<List<CustomerListItem>> list(
      @RequestParam(required = false) String q,
      @RequestParam(required = false) CustomerStatus status,
      @RequestParam(required = false) String city,
      @RequestParam(required = false) String area,
      @RequestParam(required = false) UUID employeeId,
      @RequestParam(required = false) String mobile,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    return ApiResponse.page(
        customers.list(
            new CustomerService.Filter(q, status, city, area, employeeId, mobile),
            Paging.of(page, size, sort, CustomerService.SORT_FIELDS, Sort.by("customerRef"))));
  }

  @PreAuthorize("hasAuthority('CUSTOMER_MANAGE')")
  @PostMapping("/customers")
  @ResponseStatus(HttpStatus.CREATED)
  public ApiResponse<CustomerResponse> create(
      @AuthenticationPrincipal AuthenticatedUser me,
      @Valid @RequestBody CreateCustomerRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(customers.create(body, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('CUSTOMER_VIEW_ALL')")
  @GetMapping("/customers/{id}")
  public ApiResponse<CustomerResponse> get(@PathVariable UUID id) {
    return ApiResponse.ok(customers.get(id));
  }

  @PreAuthorize("hasAuthority('CUSTOMER_MANAGE')")
  @PutMapping("/customers/{id}")
  public ApiResponse<CustomerResponse> update(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @Valid @RequestBody UpdateCustomerRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(customers.update(id, body, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('CUSTOMER_MANAGE')")
  @PostMapping("/customers/{id}/deactivate")
  public ApiResponse<CustomerResponse> deactivate(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      HttpServletRequest request) {
    return ApiResponse.ok(customers.setActive(id, false, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('CUSTOMER_MANAGE')")
  @PostMapping("/customers/{id}/activate")
  public ApiResponse<CustomerResponse> activate(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      HttpServletRequest request) {
    return ApiResponse.ok(customers.setActive(id, true, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('CUSTOMER_DOCUMENT_VIEW')")
  @GetMapping("/customers/{id}/documents")
  public ApiResponse<List<DocumentResponse>> documents(@PathVariable UUID id) {
    return ApiResponse.ok(customers.documents(id));
  }

  @PreAuthorize("hasAuthority('CUSTOMER_MANAGE') and hasAuthority('CUSTOMER_DOCUMENT_VIEW')")
  @PostMapping("/customers/{id}/documents")
  @ResponseStatus(HttpStatus.CREATED)
  public ApiResponse<DocumentResponse> addDocument(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @Valid @RequestBody DocumentRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(customers.addDocument(id, body, me, clientInfo.resolve(request)));
  }

  /** Assign, reassign or (employeeId null) unassign the collector. Returns the current one. */
  @PreAuthorize("hasAuthority('CUSTOMER_ASSIGN')")
  @PostMapping("/customers/{id}/assignment")
  public ApiResponse<AssignmentResponse> assign(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @Valid @RequestBody AssignRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(
        assignments
            .assign(id, body.employeeId(), body.reason(), me, clientInfo.resolve(request))
            .orElse(null));
  }

  /** Totals across the customer's loans (A-04 KPI strip). */
  @PreAuthorize(PROFILE)
  @GetMapping("/customers/{id}/summary")
  public ApiResponse<CustomerSummary> summary(
      @AuthenticationPrincipal AuthenticatedUser me, @PathVariable UUID id) {
    return ApiResponse.ok(profile.summary(id, me));
  }

  /** Installments not paid in full by their due date, across loans (A-04 Missed payments). */
  @PreAuthorize(PROFILE)
  @GetMapping("/customers/{id}/missed-installments")
  public ApiResponse<List<MissedInstallment>> missed(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @RequestParam(required = false) String state,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size) {
    return ApiResponse.page(
        profile.missed(
            id,
            CustomerProfileService.state(state),
            Paging.of(page, size, null, Map.of(), Sort.unsorted()),
            me));
  }

  @PreAuthorize("hasAuthority('CUSTOMER_VIEW_ALL')")
  @GetMapping("/customers/{id}/assignment-history")
  public ApiResponse<List<AssignmentResponse>> assignmentHistory(@PathVariable UUID id) {
    return ApiResponse.ok(assignments.customerHistory(id));
  }

  @PreAuthorize("hasAuthority('CUSTOMER_ASSIGN')")
  @PostMapping("/assignments/bulk")
  public ApiResponse<BulkAssignResponse> bulk(
      @AuthenticationPrincipal AuthenticatedUser me,
      @Valid @RequestBody BulkAssignRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(
        assignments.assignMany(
            body.customerIds(), body.employeeId(), body.reason(), me, clientInfo.resolve(request)));
  }
}
