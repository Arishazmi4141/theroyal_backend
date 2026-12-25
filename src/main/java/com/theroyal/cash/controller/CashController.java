package com.theroyal.cash.controller;

import com.theroyal.cash.dto.CapitalRequest;
import com.theroyal.cash.dto.CashDiscrepancyResponse;
import com.theroyal.cash.dto.CashMovementResponse;
import com.theroyal.cash.dto.CashPositions;
import com.theroyal.cash.dto.CashReconciliation;
import com.theroyal.cash.dto.DiscrepancySummary;
import com.theroyal.cash.dto.HandoverPreview;
import com.theroyal.cash.dto.HandoverRequest;
import com.theroyal.cash.dto.ResolveDiscrepancyRequest;
import com.theroyal.cash.dto.TransferRequest;
import com.theroyal.cash.service.CashDiscrepancyService;
import com.theroyal.cash.service.CashMovementType;
import com.theroyal.cash.service.CashQueryService;
import com.theroyal.cash.service.CashService;
import com.theroyal.collection.dto.ReasonRequest;
import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.math.BigDecimal;
import java.time.LocalDate;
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

/** Cash & capital (A-24, docs/07 §2.8): admin only, {@code CASH_MANAGE}. */
@RestController
@RequestMapping("/api/v1/cash")
public class CashController {

  private static final String MANAGE = "hasAuthority('CASH_MANAGE')";

  private final CashService cash;
  private final CashQueryService queries;
  private final CashDiscrepancyService discrepancies;
  private final ClientInfoResolver clientInfo;
  private final BusinessTime time;

  public CashController(
      CashService cash,
      CashQueryService queries,
      CashDiscrepancyService discrepancies,
      ClientInfoResolver clientInfo,
      BusinessTime time) {
    this.cash = cash;
    this.queries = queries;
    this.discrepancies = discrepancies;
    this.clientInfo = clientInfo;
    this.time = time;
  }

  @PreAuthorize(MANAGE)
  @PostMapping("/capital-in")
  public ResponseEntity<ApiResponse<Object>> capitalIn(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody CapitalRequest body,
      HttpServletRequest request) {
    return created(cash.capitalIn(body, key, me, clientInfo.resolve(request)));
  }

  @PreAuthorize(MANAGE)
  @PostMapping("/drawings")
  public ResponseEntity<ApiResponse<Object>> drawing(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody CapitalRequest body,
      HttpServletRequest request) {
    return created(cash.drawing(body, key, me, clientInfo.resolve(request)));
  }

  @PreAuthorize(MANAGE)
  @PostMapping("/transfers")
  public ResponseEntity<ApiResponse<Object>> transfer(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody TransferRequest body,
      HttpServletRequest request) {
    return created(cash.transfer(body, key, me, clientInfo.resolve(request)));
  }

  @PreAuthorize(MANAGE)
  @PostMapping("/handovers")
  public ResponseEntity<ApiResponse<Object>> handover(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody HandoverRequest body,
      HttpServletRequest request) {
    return created(cash.handover(body, key, me, clientInfo.resolve(request)));
  }

  /** What a handover would record (Q-15): should-hand-over, the difference, warnings. */
  @PreAuthorize(MANAGE)
  @GetMapping("/handovers/preview")
  public ApiResponse<HandoverPreview> handoverPreview(
      @RequestParam UUID employeeId, @RequestParam BigDecimal amount) {
    if (amount.signum() <= 0 || amount.scale() > 2 || amount.precision() - amount.scale() > 12) {
      throw ValidationFailedException.of("amount", "must be a positive amount in rupees");
    }
    return ApiResponse.ok(cash.previewHandover(employeeId, amount));
  }

  @PreAuthorize(MANAGE)
  @GetMapping("/discrepancies")
  public ApiResponse<List<CashDiscrepancyResponse>> discrepancies(
      @RequestParam(required = false) DiscrepancyStatus status,
      @RequestParam(required = false) DiscrepancyKind kind,
      @RequestParam(required = false) UUID employee,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    if (from != null && to != null && to.isBefore(from)) {
      throw ValidationFailedException.of("to", "must not be before 'from'");
    }
    return ApiResponse.page(
        discrepancies.list(
            new CashDiscrepancyService.Filter(
                status == null ? null : status.name(),
                kind == null ? null : kind.name(),
                employee,
                from,
                to),
            Paging.of(page, size, sort, CashDiscrepancyService.SORTS, Sort.unsorted())));
  }

  @PreAuthorize(MANAGE)
  @GetMapping("/discrepancies/summary")
  public ApiResponse<DiscrepancySummary> discrepancySummary() {
    return ApiResponse.ok(discrepancies.summary());
  }

  @PreAuthorize(MANAGE)
  @GetMapping("/discrepancies/{id}")
  public ApiResponse<CashDiscrepancyResponse> discrepancy(@PathVariable UUID id) {
    return ApiResponse.ok(discrepancies.get(id));
  }

  /** Closes a pending difference with remarks; posts nothing (Q-15). */
  @PreAuthorize(MANAGE)
  @PostMapping("/discrepancies/{id}/resolve")
  public ApiResponse<CashDiscrepancyResponse> resolve(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable UUID id,
      @Valid @RequestBody ResolveDiscrepancyRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(
        discrepancies.resolve(id, body.remarks(), me, clientInfo.resolve(request)));
  }

  @PreAuthorize(MANAGE)
  @PostMapping("/movements/{movementNo}/reverse")
  public ResponseEntity<ApiResponse<Object>> reverse(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String movementNo,
      @RequestHeader("Idempotency-Key") UUID key,
      @Valid @RequestBody ReasonRequest body,
      HttpServletRequest request) {
    return created(cash.reverse(movementNo, body, key, me, clientInfo.resolve(request)));
  }

  @PreAuthorize(MANAGE)
  @GetMapping("/movements")
  public ApiResponse<List<CashMovementResponse>> movements(
      @RequestParam(required = false) List<CashMovementType> type,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) UUID employee,
      @RequestParam(required = false) MovementStatus status,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    if (from != null && to != null && to.isBefore(from)) {
      throw ValidationFailedException.of("to", "must not be before 'from'");
    }
    return ApiResponse.page(
        queries.list(
            new CashQueryService.Filter(
                type, from, to, employee, status == null ? null : status.name()),
            Paging.of(page, size, sort, CashQueryService.SORTS, Sort.unsorted())));
  }

  @PreAuthorize(MANAGE)
  @GetMapping("/movements/{movementNo}")
  public ApiResponse<CashMovementResponse> movement(@PathVariable String movementNo) {
    return ApiResponse.ok(queries.get(movementNo));
  }

  @PreAuthorize(MANAGE)
  @GetMapping("/positions")
  public ApiResponse<CashPositions> positions() {
    return ApiResponse.ok(queries.positions());
  }

  /** Employee cash for one day (default today). */
  @PreAuthorize(MANAGE)
  @GetMapping("/reconciliation")
  public ApiResponse<CashReconciliation> reconciliation(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE)
          LocalDate date) {
    LocalDate day = date == null ? time.today() : date;
    if (day.isAfter(time.today())) {
      throw ValidationFailedException.of("date", "must not be in the future");
    }
    return ApiResponse.ok(queries.reconciliation(day));
  }

  /** Discrepancy status filter. */
  public enum DiscrepancyStatus {
    PENDING,
    RESOLVED,
    SUPERSEDED,
    CANCELLED
  }

  /** Discrepancy kind filter. */
  public enum DiscrepancyKind {
    SHORTAGE,
    EXCESS
  }

  /** Movement status filter. */
  public enum MovementStatus {
    POSTED,
    REVERSED
  }

  static ResponseEntity<ApiResponse<Object>> created(IdempotencyService.Result result) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .header("Idempotent-Replayed", Boolean.toString(result.replayed()))
        .body(ApiResponse.ok(result.body()));
  }
}
