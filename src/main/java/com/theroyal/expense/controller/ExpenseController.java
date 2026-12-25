package com.theroyal.expense.controller;

import com.theroyal.accounting.dto.CashOrBank;
import com.theroyal.collection.dto.ReasonRequest;
import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.expense.dto.ExpenseRequest;
import com.theroyal.expense.dto.ExpenseResponse;
import com.theroyal.expense.dto.ExpenseSummary;
import com.theroyal.expense.service.ExpenseQueryService;
import com.theroyal.expense.service.ExpenseService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Expenses (A-22, docs/07 §2.8): admin only, {@code EXPENSE_MANAGE}. */
@RestController
@RequestMapping("/api/v1/expenses")
public class ExpenseController {

  private static final String MANAGE = "hasAuthority('EXPENSE_MANAGE')";

  private final ExpenseService expenses;
  private final ExpenseQueryService queries;
  private final ClientInfoResolver clientInfo;
  private final BusinessTime time;

  public ExpenseController(
      ExpenseService expenses,
      ExpenseQueryService queries,
      ClientInfoResolver clientInfo,
      BusinessTime time) {
    this.expenses = expenses;
    this.queries = queries;
    this.clientInfo = clientInfo;
    this.time = time;
  }

  @PreAuthorize(MANAGE)
  @PostMapping
  public ResponseEntity<ApiResponse<Object>> create(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody ExpenseRequest body,
      HttpServletRequest request) {
    return created(expenses.create(body, key, me, clientInfo.resolve(request)));
  }

  @PreAuthorize(MANAGE)
  @PostMapping("/{expenseNo}/reverse")
  public ResponseEntity<ApiResponse<Object>> reverse(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String expenseNo,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody ReasonRequest body,
      HttpServletRequest request) {
    return created(expenses.reverse(expenseNo, body, key, me, clientInfo.resolve(request)));
  }

  @PreAuthorize(MANAGE)
  @GetMapping
  public ApiResponse<List<ExpenseResponse>> list(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) UUID category,
      @RequestParam(required = false) CashOrBank paidFrom,
      @RequestParam(required = false) ExpenseStatus status,
      @RequestParam(required = false) String q,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    requireRange(from, to);
    return ApiResponse.page(
        queries.list(
            new ExpenseQueryService.Filter(
                from, to, category, paidFrom, status == null ? null : status.name(), q),
            Paging.of(page, size, sort, ExpenseQueryService.SORTS, Sort.unsorted())));
  }

  /** Totals by category; default period: this month so far. At most 5 years. */
  @PreAuthorize(MANAGE)
  @GetMapping("/summary")
  public ApiResponse<ExpenseSummary> summary(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
    LocalDate t = to == null ? time.today() : to;
    LocalDate f = from == null ? t.withDayOfMonth(1) : from;
    requireRange(f, t);
    if (ChronoUnit.DAYS.between(f, t) > 5 * 366) {
      throw ValidationFailedException.of("from", "the period must not exceed 5 years");
    }
    return ApiResponse.ok(queries.summary(f, t));
  }

  @PreAuthorize(MANAGE)
  @GetMapping("/{expenseNo}")
  public ApiResponse<ExpenseResponse> get(@PathVariable String expenseNo) {
    return ApiResponse.ok(queries.get(expenseNo));
  }

  /** Expense status filter. */
  public enum ExpenseStatus {
    POSTED,
    REVERSED
  }

  private static void requireRange(LocalDate from, LocalDate to) {
    if (from != null && to != null && to.isBefore(from)) {
      throw ValidationFailedException.of("to", "must not be before 'from'");
    }
  }

  static ResponseEntity<ApiResponse<Object>> created(IdempotencyService.Result result) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .header("Idempotent-Replayed", Boolean.toString(result.replayed()))
        .body(ApiResponse.ok(result.body()));
  }
}
