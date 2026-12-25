package com.theroyal.accounting.controller;

import com.theroyal.accounting.dto.JournalResponse;
import com.theroyal.accounting.dto.LedgerAccountResponse;
import com.theroyal.accounting.entity.JournalType;
import com.theroyal.accounting.service.LedgerQueryService;
import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.loan.service.LoanQueryService;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Chart of accounts with balances and journals (docs/07 §2.8): admin, read-only. */
@RestController
@RequestMapping("/api/v1/ledger")
public class LedgerController {

  private static final Map<String, String> SORT_FIELDS =
      Map.of("txnDate", "txnDate", "journalNo", "journalNo", "postedAt", "postedAt");

  private final LedgerQueryService ledger;
  private final LoanQueryService loans;
  private final com.theroyal.accounting.service.LedgerStatementService statements;
  private final com.theroyal.common.time.BusinessTime time;

  public LedgerController(
      LedgerQueryService ledger,
      LoanQueryService loans,
      com.theroyal.accounting.service.LedgerStatementService statements,
      com.theroyal.common.time.BusinessTime time) {
    this.statements = statements;
    this.time = time;
    this.ledger = ledger;
    this.loans = loans;
  }

  @PreAuthorize("hasAuthority('LEDGER_VIEW')")
  @GetMapping("/accounts")
  public ApiResponse<List<LedgerAccountResponse>> accounts() {
    return ApiResponse.ok(ledger.accounts());
  }

  @PreAuthorize("hasAuthority('LEDGER_VIEW')")
  @GetMapping("/journals")
  public ApiResponse<List<JournalResponse>> journals(
      @RequestParam(required = false) String loan,
      @RequestParam(required = false) JournalType type,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    Long loanId = loan == null || loan.isBlank() ? null : loans.loanId(loan.strip());
    return ApiResponse.page(
        ledger.journals(
            new LedgerQueryService.Filter(loanId, type, from, to),
            Paging.of(
                page,
                size,
                sort,
                SORT_FIELDS,
                Sort.by(Sort.Order.desc("txnDate"), Sort.Order.desc("id"))),
            loans::loanNumbers));
  }

  /** Statement of one account (a header includes its children); default: this month so far. */
  @PreAuthorize("hasAuthority('LEDGER_VIEW')")
  @GetMapping("/accounts/{code}/statement")
  public ApiResponse<com.theroyal.accounting.dto.AccountStatement> statement(
      @PathVariable String code,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size) {
    LocalDate t = to == null ? time.today() : to;
    LocalDate f = from == null ? t.withDayOfMonth(1) : from;
    if (t.isBefore(f)) {
      throw com.theroyal.common.error.ValidationFailedException.of(
          "to", "must not be before 'from'");
    }
    if (java.time.temporal.ChronoUnit.DAYS.between(f, t) > 5 * 366) {
      throw com.theroyal.common.error.ValidationFailedException.of(
          "from", "the period must not exceed 5 years");
    }
    return ApiResponse.ok(
        statements.statement(
            code,
            f,
            t,
            Paging.of(page, size == null ? 50 : size, null, java.util.Map.of(), Sort.unsorted())));
  }

  @PreAuthorize("hasAuthority('LEDGER_VIEW')")
  @GetMapping("/journals/{journalNo}")
  public ApiResponse<JournalResponse> journal(@PathVariable String journalNo) {
    return ApiResponse.ok(ledger.journal(journalNo, loans::loanNumbers));
  }
}
