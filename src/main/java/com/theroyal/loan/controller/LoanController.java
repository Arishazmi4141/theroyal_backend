package com.theroyal.loan.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.dto.CalendarResponse;
import com.theroyal.loan.dto.InstallmentResponse;
import com.theroyal.loan.dto.LoanListItem;
import com.theroyal.loan.entity.LoanStatus;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * Loans of every type (docs/07 §2.5). Admins see everything their permissions allow; a collector
 * sees an assigned customer's daily loan through a restricted view, and anything else is 404.
 */
@RestController
@RequestMapping("/api/v1/loans")
public class LoanController {

  private static final String READ_ONE =
      "hasAnyAuthority('LOAN_DAILY_VIEW_ALL', 'LOAN_DAILY_VIEW_ASSIGNED', 'LOAN_WEEKLY_ALL',"
          + " 'LOAN_MONTHLY_ALL')";

  private final LoanQueryService loans;
  private final ClientInfoResolver clientInfo;

  public LoanController(LoanQueryService loans, ClientInfoResolver clientInfo) {
    this.loans = loans;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize("hasAnyAuthority('LOAN_DAILY_VIEW_ALL', 'LOAN_WEEKLY_ALL', 'LOAN_MONTHLY_ALL')")
  @GetMapping
  public ApiResponse<List<LoanListItem>> list(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestParam(required = false) LoanType type,
      @RequestParam(required = false) LoanStatus status,
      @RequestParam(required = false) UUID customerId,
      @RequestParam(required = false) UUID employeeId,
      @RequestParam(required = false) String q,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    return ApiResponse.page(
        loans.list(
            new LoanQueryService.Filter(type, status, customerId, employeeId, q),
            Paging.of(
                page,
                size,
                sort,
                LoanQueryService.SORT_FIELDS,
                Sort.by(Sort.Direction.DESC, "createdAt")),
            me));
  }

  @PreAuthorize(READ_ONE)
  @GetMapping("/{loanNumber}")
  public ApiResponse<Object> get(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      HttpServletRequest request) {
    return ApiResponse.ok(loans.detail(loanNumber, me, clientInfo.resolve(request)));
  }

  @PreAuthorize(READ_ONE)
  @GetMapping("/{loanNumber}/installments")
  public ApiResponse<List<InstallmentResponse>> installments(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      @RequestParam(defaultValue = "false") boolean includeSuperseded,
      HttpServletRequest request) {
    return ApiResponse.ok(
        loans.installments(loanNumber, includeSuperseded, me, clientInfo.resolve(request)));
  }

  @PreAuthorize(READ_ONE)
  @GetMapping("/{loanNumber}/calendar")
  public ApiResponse<CalendarResponse> calendar(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(defaultValue = "false") boolean includeSuperseded,
      HttpServletRequest request) {
    return ApiResponse.ok(
        loans.calendar(loanNumber, from, to, includeSuperseded, me, clientInfo.resolve(request)));
  }
}
