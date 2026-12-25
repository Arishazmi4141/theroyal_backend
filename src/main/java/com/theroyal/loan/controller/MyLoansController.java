package com.theroyal.loan.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.loan.dto.CollectorLoanResponse;
import com.theroyal.loan.entity.LoanStatus;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.security.AuthenticatedUser;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The collector's assigned daily loans (docs/07 §2.13, E-04); scope comes from the token. */
@RestController
@RequestMapping("/api/v1/me/loans")
public class MyLoansController {

  private static final Map<String, String> SORT_FIELDS =
      Map.of("loanNumber", "loanNumber", "expectedEndDate", "expectedEndDate");

  private final LoanQueryService loans;

  public MyLoansController(LoanQueryService loans) {
    this.loans = loans;
  }

  @PreAuthorize("hasAuthority('LOAN_DAILY_VIEW_ASSIGNED')")
  @GetMapping
  public ApiResponse<List<CollectorLoanResponse>> list(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestParam(required = false) LoanStatus status,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    return ApiResponse.page(
        loans.myLoans(me, status, Paging.of(page, size, sort, SORT_FIELDS, Sort.by("loanNumber"))));
  }
}
