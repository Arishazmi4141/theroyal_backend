package com.theroyal.collection.controller;

import com.theroyal.collection.dto.CollectionPreview;
import com.theroyal.collection.dto.CollectionPreviewRequest;
import com.theroyal.collection.dto.CollectionRequest;
import com.theroyal.collection.dto.ReasonRequest;
import com.theroyal.collection.dto.ReceiptListItem;
import com.theroyal.collection.dto.ReceiptResponse;
import com.theroyal.collection.dto.ReversalRequestResponse;
import com.theroyal.collection.entity.PaymentMethod;
import com.theroyal.collection.entity.PaymentStatus;
import com.theroyal.collection.service.CollectionQueryService;
import com.theroyal.collection.service.CollectionService;
import com.theroyal.collection.service.ReceiptPdfService;
import com.theroyal.collection.service.ReversalService;
import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.loan.calculation.LoanType;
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
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Collections (docs/07 §2.6, §2.14). */
@RestController
@RequestMapping("/api/v1/collections")
public class CollectionController {

  private static final String RECORD =
      "hasAnyAuthority('COLLECTION_RECORD_ANY', 'COLLECTION_RECORD_ASSIGNED')";

  private final CollectionService collections;
  private final CollectionQueryService queries;
  private final ReversalService reversals;
  private final ReceiptPdfService receiptPdf;
  private final ClientInfoResolver clientInfo;

  public CollectionController(
      CollectionService collections,
      CollectionQueryService queries,
      ReversalService reversals,
      ReceiptPdfService receiptPdf,
      ClientInfoResolver clientInfo) {
    this.collections = collections;
    this.queries = queries;
    this.reversals = reversals;
    this.receiptPdf = receiptPdf;
    this.clientInfo = clientInfo;
  }

  /** The allocation a collection would make; nothing is saved. */
  @PreAuthorize(RECORD)
  @PostMapping("/preview")
  public ApiResponse<CollectionPreview> preview(
      @AuthenticationPrincipal AuthenticatedUser me,
      @Valid @RequestBody CollectionPreviewRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(collections.preview(body, me, clientInfo.resolve(request)));
  }

  /**
   * Records a collection. {@code Idempotency-Key} is required: a retry with the same key and body
   * returns the first receipt (header {@code Idempotent-Replayed: true}).
   */
  @PreAuthorize(RECORD)
  @PostMapping
  public ResponseEntity<ApiResponse<Object>> record(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody CollectionRequest body,
      HttpServletRequest request) {
    IdempotencyService.Result result =
        collections.record(body, idempotencyKey, me, clientInfo.resolve(request));
    return created(result);
  }

  @PreAuthorize("hasAuthority('COLLECTION_VIEW_ALL')")
  @GetMapping
  public ApiResponse<List<ReceiptListItem>> list(
      @AuthenticationPrincipal AuthenticatedUser me,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
      @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
      @RequestParam(required = false) CollectionQueryService.Preset preset,
      @RequestParam(required = false) UUID employeeId,
      @RequestParam(required = false) UUID customerId,
      @RequestParam(required = false) LoanType loanType,
      @RequestParam(required = false) PaymentMethod method,
      @RequestParam(required = false) PaymentStatus status,
      @RequestParam(required = false) String q,
      @RequestParam(required = false) Integer page,
      @RequestParam(required = false) Integer size,
      @RequestParam(required = false) String sort) {
    return ApiResponse.page(
        queries.list(
            new CollectionQueryService.Filter(
                from, to, preset, employeeId, customerId, loanType, method, status, q),
            Paging.of(
                page,
                size,
                sort,
                CollectionQueryService.SORT_FIELDS,
                Sort.by(Sort.Order.desc("postedAt"), Sort.Order.desc("id"))),
            me));
  }

  @PreAuthorize("hasAnyAuthority('COLLECTION_VIEW_ALL', 'COLLECTION_VIEW_OWN')")
  @GetMapping("/{receiptNumber}")
  public ApiResponse<ReceiptResponse> get(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String receiptNumber,
      HttpServletRequest request) {
    return ApiResponse.ok(queries.detail(receiptNumber, me, clientInfo.resolve(request)));
  }

  /** The printable receipt (BR-08); same visibility as the receipt itself. */
  @PreAuthorize("hasAuthority('RECEIPT_PRINT')")
  @GetMapping("/{receiptNumber}/receipt.pdf")
  public ResponseEntity<byte[]> receiptPdf(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String receiptNumber,
      HttpServletRequest request) {
    ReceiptPdfService.Pdf pdf = receiptPdf.pdf(receiptNumber, me, clientInfo.resolve(request));
    return ResponseEntity.ok()
        .contentType(MediaType.APPLICATION_PDF)
        .header(
            HttpHeaders.CONTENT_DISPOSITION,
            ContentDisposition.inline().filename(pdf.fileName()).build().toString())
        .header(HttpHeaders.CACHE_CONTROL, "no-store")
        .body(pdf.bytes());
  }

  /** Admin reversal with a reason (spec §13). Moves money, so the key is required. */
  @PreAuthorize("hasAuthority('COLLECTION_REVERSE')")
  @PostMapping("/{receiptNumber}/reverse")
  public ResponseEntity<ApiResponse<Object>> reverse(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String receiptNumber,
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody ReasonRequest body,
      HttpServletRequest request) {
    return created(
        reversals.reverse(receiptNumber, body, idempotencyKey, me, clientInfo.resolve(request)));
  }

  /** A collector asks an admin to reverse their own receipt (Q-27). */
  @PreAuthorize("hasAuthority('COLLECTION_REVERSAL_REQUEST')")
  @PostMapping("/{receiptNumber}/reversal-requests")
  @ResponseStatus(HttpStatus.CREATED)
  public ApiResponse<ReversalRequestResponse> requestReversal(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String receiptNumber,
      @Valid @RequestBody ReasonRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(reversals.request(receiptNumber, body, me, clientInfo.resolve(request)));
  }

  static ResponseEntity<ApiResponse<Object>> created(IdempotencyService.Result result) {
    return ResponseEntity.status(HttpStatus.CREATED)
        .header("Idempotent-Replayed", Boolean.toString(result.replayed()))
        .body(ApiResponse.ok(result.body()));
  }
}
