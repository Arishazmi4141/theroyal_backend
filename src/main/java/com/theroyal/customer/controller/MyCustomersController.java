package com.theroyal.customer.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.customer.dto.AssignedCustomerResponse;
import com.theroyal.customer.service.CustomerService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * The collector's own customers (E-03/E-04). The scope comes from the token, never from request
 * parameters; customers of other collectors answer 404.
 */
@RestController
@RequestMapping("/api/v1/me/customers")
public class MyCustomersController {

  private static final Map<String, String> SORT_FIELDS =
      Map.of("customerRef", "customerRef", "fullName", "fullName", "area", "area");

  private final CustomerService customers;
  private final ClientInfoResolver clientInfo;

  public MyCustomersController(CustomerService customers, ClientInfoResolver clientInfo) {
    this.customers = customers;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize("hasAuthority('CUSTOMER_VIEW_ASSIGNED')")
  @GetMapping
  public ApiResponse<List<AssignedCustomerResponse>> list(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestParam(required = false) String q,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    return ApiResponse.page(
        customers.assignedTo(me, q, Paging.of(page, size, sort, SORT_FIELDS, Sort.by("fullName"))));
  }

  @PreAuthorize("hasAuthority('CUSTOMER_VIEW_ASSIGNED')")
  @GetMapping("/{id}")
  public ApiResponse<AssignedCustomerResponse> get(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      HttpServletRequest request) {
    return ApiResponse.ok(customers.assignedCustomer(me, id, clientInfo.resolve(request)));
  }
}
