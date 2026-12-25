package com.theroyal.loanproduct.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loanproduct.dto.CreateLoanProductRequest;
import com.theroyal.loanproduct.dto.LoanProductResponse;
import com.theroyal.loanproduct.dto.UpdateLoanProductRequest;
import com.theroyal.loanproduct.entity.ProductStatus;
import com.theroyal.loanproduct.service.LoanProductService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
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

/**
 * Loan products (docs/07 §2.4, A-29). Readable by anyone who creates loans (the wizard lists them);
 * changed only with {@code LOAN_PRODUCT_MANAGE}.
 */
@RestController
@RequestMapping("/api/v1/loan-products")
public class LoanProductController {

  private static final String READ =
      "hasAnyAuthority('LOAN_PRODUCT_MANAGE', 'LOAN_DAILY_MANAGE', 'LOAN_WEEKLY_ALL',"
          + " 'LOAN_MONTHLY_ALL')";

  private final LoanProductService products;
  private final ClientInfoResolver clientInfo;

  public LoanProductController(LoanProductService products, ClientInfoResolver clientInfo) {
    this.products = products;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize(READ)
  @GetMapping
  public ApiResponse<List<LoanProductResponse>> list(
      @RequestParam(required = false) LoanType type,
      @RequestParam(required = false) ProductStatus status,
      @RequestParam(required = false) String q) {
    return ApiResponse.ok(products.list(type, status, q));
  }

  @PreAuthorize("hasAuthority('LOAN_PRODUCT_MANAGE')")
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public ApiResponse<LoanProductResponse> create(
      @AuthenticationPrincipal AuthenticatedUser me,
      @Valid @RequestBody CreateLoanProductRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(products.create(body, me, clientInfo.resolve(request)));
  }

  @PreAuthorize(READ)
  @GetMapping("/{id}")
  public ApiResponse<LoanProductResponse> get(@PathVariable UUID id) {
    return ApiResponse.ok(products.get(id));
  }

  @PreAuthorize("hasAuthority('LOAN_PRODUCT_MANAGE')")
  @PutMapping("/{id}")
  public ApiResponse<LoanProductResponse> update(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @Valid @RequestBody UpdateLoanProductRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(products.update(id, body, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('LOAN_PRODUCT_MANAGE')")
  @PostMapping("/{id}/deactivate")
  public ApiResponse<LoanProductResponse> deactivate(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      HttpServletRequest request) {
    return ApiResponse.ok(products.setActive(id, false, me, clientInfo.resolve(request)));
  }

  @PreAuthorize("hasAuthority('LOAN_PRODUCT_MANAGE')")
  @PostMapping("/{id}/activate")
  public ApiResponse<LoanProductResponse> activate(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      HttpServletRequest request) {
    return ApiResponse.ok(products.setActive(id, true, me, clientInfo.resolve(request)));
  }
}
