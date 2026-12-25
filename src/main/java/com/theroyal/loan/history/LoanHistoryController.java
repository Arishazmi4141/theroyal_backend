package com.theroyal.loan.history;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/** {@code GET /loans/{loanNumber}/history} (A-10 History tab): admin views only. */
@RestController
public class LoanHistoryController {

  private final LoanHistoryService history;
  private final ClientInfoResolver clientInfo;

  public LoanHistoryController(LoanHistoryService history, ClientInfoResolver clientInfo) {
    this.history = history;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize("hasAnyAuthority('LOAN_DAILY_VIEW_ALL', 'LOAN_WEEKLY_ALL', 'LOAN_MONTHLY_ALL')")
  @GetMapping("/api/v1/loans/{loanNumber}/history")
  public ApiResponse<LoanHistory> history(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      HttpServletRequest request) {
    return ApiResponse.ok(history.history(loanNumber, me, clientInfo.resolve(request)));
  }
}
