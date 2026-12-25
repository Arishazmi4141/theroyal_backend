package com.theroyal.collection.service;

import com.theroyal.accounting.entity.AccountCodes;
import com.theroyal.accounting.entity.JournalType;
import com.theroyal.accounting.service.CashAccounts;
import com.theroyal.accounting.service.LedgerPostingService;
import com.theroyal.accounting.service.Posting;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.collection.dto.DecisionRequest;
import com.theroyal.collection.dto.ReasonRequest;
import com.theroyal.collection.dto.ReversalRequestResponse;
import com.theroyal.collection.entity.Payment;
import com.theroyal.collection.entity.PaymentMethod;
import com.theroyal.collection.entity.RequestStatus;
import com.theroyal.collection.entity.ReversalRequest;
import com.theroyal.collection.repository.PaymentRecords;
import com.theroyal.collection.repository.PaymentRepository;
import com.theroyal.collection.repository.ReversalRequestRepository;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.ConflictException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.customer.entity.Customer;
import com.theroyal.customer.repository.CustomerRepository;
import com.theroyal.loan.calculation.PrincipalFirst;
import com.theroyal.loan.entity.Installment;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.entity.LoanStatus;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.notification.entity.NotificationType;
import com.theroyal.notification.service.NotificationService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.security.ScopeDeniedException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reversal of a collection (spec §13): the payment becomes REVERSED, its allocations are given back
 * to the installments (later payments are not re-shuffled), a reversal journal undoes the
 * principal-first split and the cash. Admin only, with a reason. Collectors may request a reversal
 * of their own receipt (Q-27); an admin approves (which reverses) or rejects it.
 *
 * <p>Lock order everywhere: loan row first, then the request row.
 */
@Service
public class ReversalService {

  public static final String REVERSE_ENDPOINT = "POST /api/v1/collections/{receipt}/reverse";
  public static final String APPROVE_ENDPOINT = "POST /api/v1/reversal-requests/{id}/approve";

  private final PaymentRepository payments;
  private final PaymentRecords records;
  private final ReversalRequestRepository requests;
  private final LoanAccountRepository loans;
  private final LoanQueryService loanQueries;
  private final CustomerRepository customers;
  private final CashAccounts cashAccounts;
  private final LedgerPostingService ledger;
  private final IdempotencyService idempotency;
  private final NotificationService notifications;
  private final AuditService audit;
  private final CollectionQueryService queries;
  private final LoanCacheRefresher refresher;
  private final BusinessTime time;

  public ReversalService(
      PaymentRepository payments,
      PaymentRecords records,
      ReversalRequestRepository requests,
      LoanAccountRepository loans,
      LoanQueryService loanQueries,
      CustomerRepository customers,
      CashAccounts cashAccounts,
      LedgerPostingService ledger,
      IdempotencyService idempotency,
      NotificationService notifications,
      AuditService audit,
      CollectionQueryService queries,
      LoanCacheRefresher refresher,
      BusinessTime time) {
    this.payments = payments;
    this.records = records;
    this.requests = requests;
    this.loans = loans;
    this.loanQueries = loanQueries;
    this.customers = customers;
    this.cashAccounts = cashAccounts;
    this.ledger = ledger;
    this.idempotency = idempotency;
    this.notifications = notifications;
    this.audit = audit;
    this.queries = queries;
    this.refresher = refresher;
    this.time = time;
  }

  // ------------------------------------------------------------------ admin reversal

  @Transactional
  public IdempotencyService.Result reverse(
      String receiptNumber,
      ReasonRequest body,
      UUID idempotencyKey,
      AuthenticatedUser me,
      ClientInfo client) {
    Long loanId =
        payments
            .findLoanIdByReceiptNumber(receiptNumber)
            .orElseThrow(() -> new NotFoundException("Receipt"));
    LoanAccount loan = loans.findByIdForUpdate(loanId).orElseThrow();
    String reason = requireReason(body.reason());
    Map<String, Object> request = Map.of("receipt", receiptNumber, "reason", reason);
    return idempotency.execute(
        me.userId(),
        idempotencyKey,
        REVERSE_ENDPOINT,
        request,
        () -> {
          Payment p = payments.findByReceiptNumber(receiptNumber).orElseThrow();
          doReverse(p, loan, reason, null, null, me, client);
          return queries.receipt(p, me);
        });
  }

  /** Runs with the loan locked and the payment read after the lock. */
  private void doReverse(
      Payment p,
      LoanAccount loan,
      String reason,
      ReversalRequest approving,
      String note,
      AuthenticatedUser me,
      ClientInfo client) {
    if (!p.isPosted()) {
      throw new ConflictException("PAYMENT_ALREADY_REVERSED", "This receipt is already reversed");
    }
    requireReversible(p);
    if (loan.getStatus() != LoanStatus.ACTIVE) {
      throw new BusinessRuleException(
          "LOAN_NOT_ACTIVE",
          "This loan is " + loan.getStatus().name() + " and its collections cannot be reversed");
    }
    LocalDate today = time.today();
    Instant now = time.now();
    BigDecimal amount = p.getAmount();

    List<PaymentRecords.AllocationRow> allocations =
        records.allocationsOf(List.of(p.getId())).getOrDefault(p.getId(), List.of());
    Map<Long, Installment> rows =
        loanQueries.state(loan).rows().stream()
            .collect(Collectors.toMap(Installment::getId, Function.identity()));
    Set<Long> touched = new HashSet<>();
    for (PaymentRecords.AllocationRow a : allocations) {
      rows.get(a.installmentId()).release(a.amount());
      touched.add(a.installmentId());
    }

    BigDecimal before = loan.getTotalCollected();
    PrincipalFirst.Split split =
        PrincipalFirst.split(loan.totalPrincipal(), before, before.subtract(amount));
    CashAccounts.Account cash = cashAccounts.byId(p.getCashAccountId());
    long collectionJournal =
        records
            .collectionJournalId(p.getId())
            .orElseThrow(() -> new IllegalStateException("payment without journal"));
    LedgerPostingService.Posted journal =
        ledger.post(
            Posting.builder(
                    JournalType.COLLECTION_REVERSAL,
                    today,
                    "Reversal of " + p.getReceiptNumber() + " on " + loan.getLoanNumber())
                .loan(loan.getId())
                .payment(p.getId())
                .reversalOf(collectionJournal)
                .actor(me.userId())
                .debit(AccountCodes.LOANS_RECEIVABLE, loan.getId(), split.principal().negate())
                .debit(AccountCodes.INTEREST_INCOME, loan.getId(), split.interest().negate())
                .credit(cash.code(), null, amount)
                .build());

    p.markReversed();
    ReversalRequest request =
        approving != null
            ? approving
            : requests.findByPaymentIdAndStatus(p.getId(), RequestStatus.PENDING).orElse(null);
    if (request != null) {
      String decision = note != null ? note : "Reversed by an admin: " + reason;
      request.decide(
          true, me.userId(), decision.length() > 300 ? decision.substring(0, 300) : decision, now);
    }
    payments.flush();
    records.insertReversal(
        new PaymentRecords.ReversalRow(
            p.getId(),
            reason,
            split.principal(),
            split.interest(),
            journal.journalId(),
            request == null ? null : request.getId(),
            me.userId(),
            now));
    loan.applyReversal(
        amount,
        split.principal(),
        split.interest(),
        payments.lastPostedPaymentDate(loan.getId(), p.getId()).orElse(null),
        me.userId());
    refresher.refresh(loan, touched, today);

    if (request != null) {
      notifications.notifyUser(
          request.getRequestedBy(),
          NotificationType.REQUEST,
          "Reversal approved: " + p.getReceiptNumber(),
          request.getDecisionNote(),
          "/employee/requests");
    }
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("loanNumber", loan.getLoanNumber());
    details.put("amount", amount.toPlainString());
    details.put("reason", reason);
    details.put("principalDelta", split.principal().toPlainString());
    details.put("interestDelta", split.interest().toPlainString());
    details.put("cashAccount", cash.code());
    details.put("journalNo", journal.journalNo());
    details.put("requestId", request == null ? null : request.getPublicId().toString());
    audit.record(
        AuditEntry.of(AuditAction.PAYMENT_REVERSED)
            .actor(me.userId(), me.role())
            .entity("PAYMENT", p.getReceiptNumber())
            .after(details)
            .client(client)
            .build());
  }

  // ------------------------------------------------------------------ requests (Q-27)

  /** A collector asks to reverse their own receipt. */
  @Transactional(noRollbackFor = ScopeDeniedException.class)
  public ReversalRequestResponse request(
      String receiptNumber, ReasonRequest body, AuthenticatedUser me, ClientInfo client) {
    Payment p =
        payments
            .findByReceiptNumber(receiptNumber)
            .orElseThrow(() -> new NotFoundException("Receipt"));
    if (p.getCollectedByUserId() != me.userId()) {
      audit.record(
          AuditEntry.of(AuditAction.ACCESS_DENIED_SCOPE)
              .actor(me.userId(), me.role())
              .entity("PAYMENT", p.getReceiptNumber())
              .after(Map.of("reason", "NOT_OWN_RECEIPT"))
              .client(client)
              .build());
      throw new ScopeDeniedException("Receipt");
    }
    if (!p.isPosted()) {
      throw new ConflictException("PAYMENT_ALREADY_REVERSED", "This receipt is already reversed");
    }
    requireReversible(p);
    if (requests.findByPaymentIdAndStatus(p.getId(), RequestStatus.PENDING).isPresent()) {
      throw new ConflictException(
          "REVERSAL_ALREADY_REQUESTED", "A reversal of this receipt is already waiting");
    }
    String reason = requireReason(body.reason());
    ReversalRequest r =
        requests.saveAndFlush(new ReversalRequest(p.getId(), me.userId(), reason, time.now()));
    notifications.notifyAdmins(
        NotificationType.REQUEST,
        "Reversal requested: " + p.getReceiptNumber(),
        reason,
        "/admin/collections/" + p.getReceiptNumber());
    audit.record(
        AuditEntry.of(AuditAction.REVERSAL_REQUESTED)
            .actor(me.userId(), me.role())
            .entity("PAYMENT", p.getReceiptNumber())
            .after(Map.of("requestId", r.getPublicId().toString(), "reason", reason))
            .client(client)
            .build());
    return responses(List.of(r)).get(0);
  }

  /** Approving reverses the payment with the collector's reason. */
  @Transactional
  public IdempotencyService.Result approve(
      UUID requestId,
      DecisionRequest body,
      UUID idempotencyKey,
      AuthenticatedUser me,
      ClientInfo client) {
    Long paymentId =
        requests
            .findPaymentIdByPublicId(requestId)
            .orElseThrow(() -> new NotFoundException("Reversal request"));
    Long loanId = payments.findLoanIdById(paymentId).orElseThrow();
    LoanAccount loan = loans.findByIdForUpdate(loanId).orElseThrow();
    String note = Texts.clean(body == null ? null : body.note());
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("id", requestId.toString());
    request.put("note", note);
    return idempotency.execute(
        me.userId(),
        idempotencyKey,
        APPROVE_ENDPOINT,
        request,
        () -> {
          ReversalRequest r = requests.findByPublicIdForUpdate(requestId).orElseThrow();
          requirePending(r);
          Payment p = payments.findById(paymentId).orElseThrow();
          doReverse(p, loan, r.getReason(), r, note, me, client);
          return responses(List.of(r)).get(0);
        });
  }

  @Transactional
  public ReversalRequestResponse reject(
      UUID requestId, DecisionRequest body, AuthenticatedUser me, ClientInfo client) {
    String note = Texts.clean(body == null ? null : body.note());
    if (note == null) {
      throw ValidationFailedException.of("note", "is required to reject a request");
    }
    ReversalRequest r =
        requests
            .findByPublicIdForUpdate(requestId)
            .orElseThrow(() -> new NotFoundException("Reversal request"));
    requirePending(r);
    r.decide(false, me.userId(), note, time.now());
    requests.flush();
    Payment p = payments.findById(r.getPaymentId()).orElseThrow();
    notifications.notifyUser(
        r.getRequestedBy(),
        NotificationType.REQUEST,
        "Reversal rejected: " + p.getReceiptNumber(),
        note,
        "/employee/requests");
    audit.record(
        AuditEntry.of(AuditAction.REVERSAL_REJECTED)
            .actor(me.userId(), me.role())
            .entity("PAYMENT", p.getReceiptNumber())
            .after(Map.of("requestId", r.getPublicId().toString(), "note", note))
            .client(client)
            .build());
    return responses(List.of(r)).get(0);
  }

  /** The admin queue (A-13); default PENDING, newest first. */
  @Transactional(readOnly = true)
  public Page<ReversalRequestResponse> list(RequestStatus status, Pageable pageable) {
    Page<ReversalRequest> page =
        requests.findByStatus(status == null ? RequestStatus.PENDING : status, pageable);
    return new PageImpl<>(responses(page.getContent()), pageable, page.getTotalElements());
  }

  /** The caller's own requests (E-15). */
  @Transactional(readOnly = true)
  public List<ReversalRequestResponse> mine(AuthenticatedUser me) {
    return responses(requests.findByRequestedByOrderByRequestedAtDesc(me.userId()));
  }

  /** Renewal settlements and payments overtaken by a top-up cannot be reversed. */
  private void requireReversible(Payment p) {
    if (p.getMethod() == PaymentMethod.RENEWAL) {
      throw new BusinessRuleException(
          "RENEWAL_SETTLEMENT_NOT_REVERSIBLE",
          "This receipt settled a loan through its renewal and cannot be reversed");
    }
    if (records.touchesSupersededInstallment(p.getId())) {
      throw new BusinessRuleException(
          "PAYMENT_BEFORE_SCHEDULE_CHANGE",
          "This receipt paid installments that a later top-up replaced; record a correction"
              + " instead of reversing it");
    }
  }

  private static void requirePending(ReversalRequest r) {
    if (!r.isPending()) {
      throw new ConflictException(
          "REQUEST_ALREADY_DECIDED", "This request was already " + r.getStatus().name());
    }
  }

  private static String requireReason(String reason) {
    String cleaned = Texts.clean(reason);
    if (cleaned == null || cleaned.length() < 5) {
      throw ValidationFailedException.of("reason", "must be at least 5 characters");
    }
    return cleaned;
  }

  private List<ReversalRequestResponse> responses(List<ReversalRequest> list) {
    if (list.isEmpty()) {
      return List.of();
    }
    Map<Long, Payment> paymentById =
        payments.findAllById(list.stream().map(ReversalRequest::getPaymentId).toList()).stream()
            .collect(Collectors.toMap(Payment::getId, Function.identity()));
    Map<Long, String> loanNumbers =
        loanQueries.loanNumbers(
            paymentById.values().stream().map(Payment::getLoanId).collect(Collectors.toSet()));
    Map<Long, String> customerNames =
        customers
            .findAllById(
                paymentById.values().stream()
                    .map(Payment::getCustomerId)
                    .collect(Collectors.toSet()))
            .stream()
            .collect(Collectors.toMap(Customer::getId, Customer::getFullName));
    Set<Long> userIds = new HashSet<>();
    for (ReversalRequest r : list) {
      userIds.add(r.getRequestedBy());
      if (r.getDecidedBy() != null) {
        userIds.add(r.getDecidedBy());
      }
    }
    Map<Long, String> names = records.userNames(userIds);
    return list.stream()
        .map(r -> {
          Payment p = paymentById.get(r.getPaymentId());
          return new ReversalRequestResponse(
              r.getPublicId(),
              "REVERSAL",
              r.getStatus().name(),
              r.getReason(),
              r.getRequestedAt(),
              names.get(r.getRequestedBy()),
              r.getDecidedAt(),
              r.getDecidedBy() == null ? null : names.get(r.getDecidedBy()),
              r.getDecisionNote(),
              p.getReceiptNumber(),
              p.getStatus().name(),
              p.getPaymentDate(),
              p.getAmount(),
              p.getMethod().name(),
              loanNumbers.get(p.getLoanId()),
              customerNames.get(p.getCustomerId()));
        })
        .toList();
  }
}
