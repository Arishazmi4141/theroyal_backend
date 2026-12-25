package com.theroyal.expense.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.expense.dto.ExpenseCategoryRequest;
import com.theroyal.expense.dto.ExpenseCategoryResponse;
import com.theroyal.expense.dto.UpdateExpenseCategoryRequest;
import com.theroyal.expense.service.ExpenseCategoryService;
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
 * Expense categories (A-29 tab 5): read by whoever records expenses, changed in settings ({@code
 * SETTINGS_MANAGE}).
 */
@RestController
@RequestMapping("/api/v1/expense-categories")
public class ExpenseCategoryController {

  private static final String READ = "hasAnyAuthority('EXPENSE_MANAGE', 'SETTINGS_MANAGE')";
  private static final String MANAGE = "hasAuthority('SETTINGS_MANAGE')";

  private final ExpenseCategoryService categories;
  private final ClientInfoResolver clientInfo;

  public ExpenseCategoryController(
      ExpenseCategoryService categories, ClientInfoResolver clientInfo) {
    this.categories = categories;
    this.clientInfo = clientInfo;
  }

  @PreAuthorize(READ)
  @GetMapping
  public ApiResponse<List<ExpenseCategoryResponse>> list(
      @RequestParam(required = false) CategoryStatus status) {
    return ApiResponse.ok(categories.list(status == null ? null : status.name()));
  }

  @PreAuthorize(READ)
  @GetMapping("/{id}")
  public ApiResponse<ExpenseCategoryResponse> get(@PathVariable UUID id) {
    return ApiResponse.ok(categories.get(id));
  }

  @PreAuthorize(MANAGE)
  @PostMapping
  @ResponseStatus(HttpStatus.CREATED)
  public ApiResponse<ExpenseCategoryResponse> create(
      @AuthenticationPrincipal AuthenticatedUser me,
      @Valid @RequestBody ExpenseCategoryRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(categories.create(body, me, clientInfo.resolve(request)));
  }

  @PreAuthorize(MANAGE)
  @PutMapping("/{id}")
  public ApiResponse<ExpenseCategoryResponse> update(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @Valid @RequestBody UpdateExpenseCategoryRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(categories.update(id, body, me, clientInfo.resolve(request)));
  }

  @PreAuthorize(MANAGE)
  @PostMapping("/{id}/deactivate")
  public ApiResponse<ExpenseCategoryResponse> deactivate(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      HttpServletRequest request) {
    return ApiResponse.ok(categories.setActive(id, false, me, clientInfo.resolve(request)));
  }

  @PreAuthorize(MANAGE)
  @PostMapping("/{id}/activate")
  public ApiResponse<ExpenseCategoryResponse> activate(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      HttpServletRequest request) {
    return ApiResponse.ok(categories.setActive(id, true, me, clientInfo.resolve(request)));
  }

  /** Category status filter. */
  public enum CategoryStatus {
    ACTIVE,
    INACTIVE
  }
}
