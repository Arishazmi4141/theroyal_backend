package com.theroyal.collection.controller;

import com.theroyal.collection.dto.ReceiptListItem;
import com.theroyal.collection.service.CollectionQueryService;
import com.theroyal.common.api.ApiResponse;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import java.util.List;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** Payments of one loan (A-10, E-06); same access rules as the loan. */
@RestController
public class LoanPaymentsController {

  private final CollectionQueryService queries;
  private final ClientInfoResolver clientInfo;

  public LoanPaymentsController(CollectionQueryService queries, ClientInfoResolver clientInfo) {
    this.queries = queries;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize(
      "hasAnyAuthority('LOAN_DAILY_VIEW_ALL', 'LOAN_DAILY_VIEW_ASSIGNED', 'LOAN_WEEKLY_ALL',"
          + " 'LOAN_MONTHLY_ALL')")
  @GetMapping("/api/v1/loans/{loanNumber}/payments")
  public ApiResponse<List<ReceiptListItem>> payments(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      HttpServletRequest request) {
    return ApiResponse.ok(queries.loanPayments(loanNumber, me, clientInfo.resolve(request)));
  }
}
