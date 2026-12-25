package com.theroyal.loan.settlement;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfoResolver;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import java.math.BigDecimal;
import java.util.UUID;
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
 * Settlement, waivers, write-off and closure (docs/07 §2.5, A-10 actions), admin only. The caller
 * also needs the permission that manages the loan's type (403 otherwise).
 */
@RestController
@RequestMapping("/api/v1/loans/{loanNumber}")
public class SettlementController {

  private static final String MANAGE =
      "hasAnyAuthority('LOAN_DAILY_MANAGE', 'LOAN_WEEKLY_ALL', 'LOAN_MONTHLY_ALL')";

  private final SettlementService settlements;
  private final ClientInfoResolver clientInfo;

  public SettlementController(SettlementService settlements, ClientInfoResolver clientInfo) {
    this.settlements = settlements;
    this.clientInfo = clientInfo;
  }

  /** Balances to settle today; with {@code amount}, the outcome of settling for it. */
  @PreAuthorize(MANAGE)
  @GetMapping("/settlement-quote")
  public ApiResponse<SettlementQuote> quote(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      @RequestParam(required = false) @DecimalMin("0.01") @Digits(integer = 12, fraction = 2)
          BigDecimal amount) {
    return ApiResponse.ok(settlements.quote(loanNumber, amount, me));
  }

  /**
   * Collects a settlement and waives the rest of the interest. {@code Idempotency-Key} required.
   */
  @PreAuthorize(MANAGE + " and hasAuthority('COLLECTION_RECORD_ANY')")
  @PostMapping("/settle")
  public ResponseEntity<ApiResponse<Object>> settle(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody SettleRequest body,
      HttpServletRequest request) {
    return replayable(
        settlements.settle(loanNumber, body, idempotencyKey, me, clientInfo.resolve(request)));
  }

  /** Forgives contract interest still owed. {@code Idempotency-Key} required. */
  @PreAuthorize(MANAGE)
  @PostMapping("/waivers")
  public ResponseEntity<ApiResponse<Object>> waive(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody WaiverRequest body,
      HttpServletRequest request) {
    return replayable(
        settlements.waiveInterest(
            loanNumber, body, idempotencyKey, me, clientInfo.resolve(request)));
  }

  /** Writes the loan off. {@code Idempotency-Key} required. */
  @PreAuthorize(MANAGE)
  @PostMapping("/write-off")
  public ResponseEntity<ApiResponse<Object>> writeOff(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      @RequestHeader("Idempotency-Key") UUID idempotencyKey,
      @Valid @RequestBody WriteOffRequest body,
      HttpServletRequest request) {
    return replayable(
        settlements.writeOff(loanNumber, body, idempotencyKey, me, clientInfo.resolve(request)));
  }

  /** Closes a loan with nothing left to pay. The body (a note) is optional. */
  @PreAuthorize(MANAGE)
  @PostMapping("/close")
  public ApiResponse<Object> close(
      @AuthenticationPrincipal AuthenticatedUser me,
      @PathVariable String loanNumber,
      @Valid @RequestBody(required = false) CloseRequest body,
      HttpServletRequest request) {
    return ApiResponse.ok(settlements.close(loanNumber, body, me, clientInfo.resolve(request)));
  }

  private static ResponseEntity<ApiResponse<Object>> replayable(IdempotencyService.Result result) {
    return ResponseEntity.ok()
        .header("Idempotent-Replayed", Boolean.toString(result.replayed()))
        .body(ApiResponse.ok(result.body()));
  }
}
