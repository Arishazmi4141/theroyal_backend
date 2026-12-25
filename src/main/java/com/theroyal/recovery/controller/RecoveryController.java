package com.theroyal.recovery.controller;

import com.theroyal.collection.dto.ReasonRequest;
import com.theroyal.collection.service.ReceiptPdfService;
import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.recovery.dto.LoanRecoveries;
import com.theroyal.recovery.dto.RecoveryRequest;
import com.theroyal.recovery.dto.RecoveryResponse;
import com.theroyal.recovery.service.RecoveryQueryService;
import com.theroyal.recovery.service.RecoveryReceipts;
import com.theroyal.recovery.service.RecoveryService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.springframework.data.domain.Sort;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ContentDisposition;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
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

/**
 * Recovery after write-off (docs/07 §2.5, spec §12), admin only. Recording needs the permission
 * that manages the loan's type as well (403 otherwise).
 */
@RestController
@RequestMapping("/api/v1")
public class RecoveryController {

  private static final String MANAGE =
      "hasAnyAuthority('LOAN_DAILY_MANAGE', 'LOAN_WEEKLY_ALL', 'LOAN_MONTHLY_ALL')";

  private final RecoveryService recoveries;
  private final RecoveryQueryService queries;
  private final RecoveryReceipts receipts;
  private final ClientInfoResolver clientInfo;

  public RecoveryController(
      RecoveryService recoveries,
      RecoveryQueryService queries,
      RecoveryReceipts receipts,
      ClientInfoResolver clientInfo) {
    this.recoveries = recoveries;
    this.queries = queries;
    this.receipts = receipts;
    this.clientInfo = clientInfo;
  }

  /** Records money received on a written-off loan. {@code Idempotency-Key} required. */
  @PreAuthorize(MANAGE + " and hasAuthority('COLLECTION_RECORD_ANY')")
  @PostMapping("/loans/{loanNumber}/recoveries")
  public ResponseEntity<ApiResponse<Object>> record(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody RecoveryRequest body,
      HttpServletRequest request) {
    IdempotencyService.Result result =
        recoveries.record(loanNumber, body, idempotencyKey, me, clientInfo.resolve(request));
    return ResponseEntity.status(HttpStatus.CREATED)
        .header("Idempotent-Replayed", Boolean.toString(result.replayed()))
        .body(ApiResponse.ok(result.body()));
  }

  /** What a loan wrote off and what has been recovered since. */
  @PreAuthorize(MANAGE)
  @GetMapping("/loans/{loanNumber}/recoveries")
  public ApiResponse<LoanRecoveries> ofLoan(
      @AuthenticationPrincipal AuthenticatedUser me, @PathVariable String loanNumber) {
    return ApiResponse.ok(recoveries.ofLoan(loanNumber, me));
  }

  @PreAuthorize("hasAuthority('COLLECTION_VIEW_ALL')")
  @GetMapping("/recoveries")
  public ApiResponse<List<RecoveryResponse>> list(
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) RecoveryStatus status,
      @RequestParam(required = false) String q,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    return ApiResponse.page(
        queries.list(
            new RecoveryQueryService.Filter(from, to, status == null ? null : status.name(), q),
            Paging.of(page, size, sort, RecoveryQueryService.SORTS, Sort.unsorted())));
  }

  @PreAuthorize("hasAuthority('COLLECTION_VIEW_ALL')")
  @GetMapping("/recoveries/{receiptNumber}")
  public ApiResponse<RecoveryResponse> get(@PathVariable String receiptNumber) {
    return ApiResponse.ok(queries.get(receiptNumber));
  }

  /** The printable recovery receipt (BR-08). */
  @PreAuthorize("hasAuthority('COLLECTION_VIEW_ALL') and hasAuthority('RECEIPT_PRINT')")
  @GetMapping("/recoveries/{receiptNumber}/receipt.pdf")
  public ResponseEntity<byte[]> receiptPdf(@PathVariable String receiptNumber) {
    ReceiptPdfService.Pdf pdf = receipts.pdf(receiptNumber);
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_PDF)
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.inline().filename(pdf.fileName()).build().toString())
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(pdf.bytes());
  }

  /** Reverses a recovery with a reason, dated today. {@code Idempotency-Key} required. */
  @PreAuthorize("hasAuthority('COLLECTION_REVERSE')")
  @PostMapping("/recoveries/{receiptNumber}/reverse")
  public ResponseEntity<ApiResponse<Object>> reverse(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String receiptNumber,
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody ReasonRequest body,
      HttpServletRequest request) {
    IdempotencyService.Result result =
        recoveries.reverse(receiptNumber, body, idempotencyKey, me, clientInfo.resolve(request));
    return ResponseEntity.ok()
        .header("Idempotent-Replayed", Boolean.toString(result.replayed()))
        .body(ApiResponse.ok(result.body()));
  }

  /** Status filter values. */
  public enum RecoveryStatus {
    POSTED,
    REVERSED
  }
}
