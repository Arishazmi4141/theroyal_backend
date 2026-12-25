package com.theroyal.collection.service;

import com.theroyal.accounting.entity.AccountCodes;
import com.theroyal.accounting.entity.JournalType;
import com.theroyal.accounting.service.CashAccounts;
import com.theroyal.accounting.service.LedgerPostingService;
import com.theroyal.accounting.service.Posting;
import com.theroyal.assignment.repository.AssignmentRepository;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.collection.dto.AllocationLine;
import com.theroyal.collection.dto.CollectionPreview;
import com.theroyal.collection.dto.CollectionPreviewRequest;
import com.theroyal.collection.dto.CollectionRequest;
import com.theroyal.collection.dto.CollectionResult;
import com.theroyal.collection.entity.Payment;
import com.theroyal.collection.entity.PaymentMethod;
import com.theroyal.collection.repository.PaymentRecords;
import com.theroyal.collection.repository.PaymentRepository;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.common.money.Rupees;
import com.theroyal.common.numbering.NumberSequenceService;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.customer.repository.CustomerRepository;
import com.theroyal.loan.calculation.Amounts;
import com.theroyal.loan.calculation.FifoAllocator;
import com.theroyal.loan.calculation.InstallmentSnapshot;
import com.theroyal.loan.calculation.LoanPosition;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.calculation.PrincipalFirst;
import com.theroyal.loan.entity.Installment;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.entity.LoanStatus;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.service.LoanLinks;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.loan.service.LoanQueryService.LoanState;
import com.theroyal.notification.entity.NotificationType;
import com.theroyal.notification.service.NotificationService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.security.Permissions;
import com.theroyal.security.ScopeDeniedException;
import com.theroyal.security.ScopeGuard;
import com.theroyal.settings.service.SettingsService;
import com.theroyal.settings.value.CollectionPolicy;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Records collections (spec §5): oldest installment first, principal first, one journal, one
 * receipt, all in one transaction with the loan row locked. Collectors may collect only on daily
 * loans of currently assigned customers and only for today (Q-30); admins on any active loan.
 */
@Service
public class CollectionService {

  public static final String ENDPOINT = "POST /api/v1/collections";

  /** Receipt numbers restart each IST day the receipt is recorded (D-64). */
  public static final DateTimeFormatter RECEIPT_DAY = DateTimeFormatter.ofPattern("yyMMdd");

  private static final DateTimeFormatter DISPLAY_DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy");

  /** The allocation of an amount over the open installments, oldest first. */
  record Plan(
      List<FifoAllocator.Take> takes, Map<Long, BigDecimal> amounts, BigDecimal outstanding) {}

  private final LoanAccountRepository loans;
  private final LoanQueryService loanQueries;
  private final CustomerRepository customers;
  private final PaymentRepository payments;
  private final PaymentRecords records;
  private final CashAccounts cashAccounts;
  private final LedgerPostingService ledger;
  private final NumberSequenceService numbers;
  private final IdempotencyService idempotency;
  private final SettingsService settings;
  private final ScopeGuard scope;
  private final AssignmentRepository assignments;
  private final AuditService audit;
  private final NotificationService notifications;
  private final CollectionQueryService queries;
  private final LoanCacheRefresher refresher;
  private final BusinessTime time;

  public CollectionService(
      LoanAccountRepository loans,
      LoanQueryService loanQueries,
      CustomerRepository customers,
      PaymentRepository payments,
      PaymentRecords records,
      CashAccounts cashAccounts,
      LedgerPostingService ledger,
      NumberSequenceService numbers,
      IdempotencyService idempotency,
      SettingsService settings,
      ScopeGuard scope,
      AssignmentRepository assignments,
      AuditService audit,
      NotificationService notifications,
      CollectionQueryService queries,
      LoanCacheRefresher refresher,
      BusinessTime time) {
    this.loans = loans;
    this.loanQueries = loanQueries;
    this.customers = customers;
    this.payments = payments;
    this.records = records;
    this.cashAccounts = cashAccounts;
    this.ledger = ledger;
    this.numbers = numbers;
    this.idempotency = idempotency;
    this.settings = settings;
    this.scope = scope;
    this.assignments = assignments;
    this.audit = audit;
    this.notifications = notifications;
    this.queries = queries;
    this.refresher = refresher;
    this.time = time;
  }

  // ------------------------------------------------------------------ preview

  /** What the collection would do; nothing is saved (D-28). */
  @Transactional(noRollbackFor = ScopeDeniedException.class)
  public CollectionPreview preview(
      CollectionPreviewRequest r, AuthenticatedUser me, ClientInfo client) {
    LoanAccount loan =
        loans.findByLoanNumber(r.loanNumber()).orElseThrow(() -> new NotFoundException("Loan"));
    requireCollectable(loan, me, client);
    LocalDate today = time.today();
    requireActive(loan);
    LocalDate pd = paymentDate(r.paymentDate(), loan, today, me, settings.collectionPolicy());
    LoanState s = loanQueries.state(loan);
    Plan plan = plan(s, r.amount());
    LoanPosition before = loanQueries.position(s, today);
    LoanPosition after = loanQueries.positionAfter(s, plan.amounts(), r.amount(), pd, today);
    List<AllocationLine> lines = lines(s, plan, pd);
    CollectionPreview.Clears clears = clears(lines);
    boolean fullyPaid = after.totalOutstanding().signum() == 0;
    return new CollectionPreview(
        loan.getLoanNumber(),
        customers.findById(loan.getCustomerId()).orElseThrow().getFullName(),
        r.amount(),
        pd,
        lines,
        clears,
        loanQueries.balancesOf(s, before),
        loanQueries.balancesOf(s, after),
        fullyPaid,
        summary(loan.getLoanType(), clears, pd, today, after.arrears(), fullyPaid));
  }

  // ------------------------------------------------------------------ record

  /**
   * Records a collection. The loan row is locked first, so concurrent collections on one loan run
   * one after the other and each validates against the balance left by the previous one.
   */
  @Transactional(noRollbackFor = ScopeDeniedException.class)
  public IdempotencyService.Result record(
      CollectionRequest r, UUID idempotencyKey, AuthenticatedUser me, ClientInfo client) {
    LoanAccount loan =
        loans
            .findByLoanNumberForUpdate(r.loanNumber())
            .orElseThrow(() -> new NotFoundException("Loan"));
    Long employeeId = requireCollectable(loan, me, client);
    return idempotency.execute(
        me.userId(),
        idempotencyKey,
        ENDPOINT,
        r,
        () -> doRecord(loan, employeeId, r, me, client, true));
  }

  /**
   * A collection that is part of another operation (a settlement, spec §11) on a loan the caller
   * has already locked: the same checks, receipt, allocation, journal and audit as {@code POST
   * /collections}, but no "ready to close" notice, since the caller decides what follows.
   */
  @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = ScopeDeniedException.class)
  public CollectionResult recordWithin(
      LoanAccount loan, CollectionRequest r, AuthenticatedUser me, ClientInfo client) {
    Long employeeId = requireCollectable(loan, me, client);
    return doRecord(loan, employeeId, r, me, client, false);
  }

  private CollectionResult doRecord(
      LoanAccount loan,
      Long employeeId,
      CollectionRequest r,
      AuthenticatedUser me,
      ClientInfo client,
      boolean announceReady) {
    LocalDate today = time.today();
    if (r.method() == PaymentMethod.RENEWAL) {
      throw ValidationFailedException.of("method", "RENEWAL is recorded by a loan renewal only");
    }
    requireActive(loan);
    CollectionPolicy policy = settings.collectionPolicy();
    LocalDate pd = paymentDate(r.paymentDate(), loan, today, me, policy);
    String backdateReason = backdateReason(r.backdateReason(), pd, today);
    String reference = Texts.clean(r.referenceNo());
    if (r.method().needsReference() && reference == null) {
      throw ValidationFailedException.of("referenceNo", "is required for " + r.method().name());
    }
    BigDecimal amount = r.amount();

    LoanState s = loanQueries.state(loan);
    Plan plan = plan(s, amount);
    BigDecimal before = loan.getTotalCollected();
    PrincipalFirst.Split split =
        PrincipalFirst.split(loan.totalPrincipal(), before, before.add(amount));
    CashAccounts.Account cash =
        cashAccounts.forCollection(
            r.method() != PaymentMethod.CASH, employeeId, policy.employeeCashTracking());
    String receipt = numbers.nextInPeriod(NumberSequenceService.RECEIPT, today.format(RECEIPT_DAY));

    Payment payment =
        payments.save(
            Payment.post(
                new Payment.Draft(
                    receipt,
                    loan.getId(),
                    loan.getCustomerId(),
                    me.userId(),
                    employeeId,
                    pd,
                    time.now(),
                    amount,
                    r.method(),
                    reference,
                    Texts.cleanMultiline(r.notes()),
                    split.principal(),
                    split.interest(),
                    cash.id(),
                    plan.outstanding().subtract(amount),
                    backdateReason)));
    records.insertAllocations(payment.getId(), plan.amounts());
    Map<Long, Installment> rows =
        s.rows().stream().collect(Collectors.toMap(Installment::getId, Function.identity()));
    for (FifoAllocator.Take take : plan.takes()) {
      rows.get(take.installmentId()).allocate(take.amount(), pd);
    }
    loan.applyCollection(amount, split.principal(), split.interest(), pd, me.userId());

    LedgerPostingService.Posted journal =
        ledger.post(
            Posting.builder(
                    JournalType.COLLECTION,
                    pd,
                    "Collection " + receipt + " on " + loan.getLoanNumber())
                .loan(loan.getId())
                .payment(payment.getId())
                .actor(me.userId())
                .debit(cash.code(), null, amount)
                .credit(AccountCodes.LOANS_RECEIVABLE, loan.getId(), split.principal())
                .credit(AccountCodes.INTEREST_INCOME, loan.getId(), split.interest())
                .build());

    LoanCacheRefresher.Refreshed after = refresher.refresh(loan, plan.amounts().keySet(), today);
    if (announceReady && loan.isReadyToClose()) {
      notifications.notifyAdmins(
          NotificationType.READY_TO_CLOSE,
          "Loan " + loan.getLoanNumber() + " is fully paid",
          "Outstanding is ₹0.00 after receipt " + receipt + ". Confirm the closure.",
          LoanLinks.admin(loan.getLoanType(), loan.getLoanNumber()));
    }

    Map<String, Object> details = new LinkedHashMap<>();
    details.put("loanNumber", loan.getLoanNumber());
    details.put("amount", amount.toPlainString());
    details.put("method", r.method().name());
    details.put("paymentDate", pd.toString());
    details.put("backdateReason", backdateReason);
    details.put("principalPortion", split.principal().toPlainString());
    details.put("interestPortion", split.interest().toPlainString());
    details.put("cashAccount", cash.code());
    details.put("journalNo", journal.journalNo());
    details.put("installments", plan.takes().size());
    details.put("outstandingAfter", after.position().totalOutstanding().toPlainString());
    audit.record(
        AuditEntry.of(AuditAction.PAYMENT_POSTED)
            .actor(me.userId(), me.role())
            .entity("PAYMENT", receipt)
            .after(details)
            .client(client)
            .build());

    return new CollectionResult(
        queries.receipt(payment, me),
        loanQueries.balancesOf(after.state(), after.position()),
        loan.isReadyToClose());
  }

  /** The non-cash credit a carry-forward renewal makes on the old loan. */
  public record RenewalCredit(
      Payment payment, PrincipalFirst.Split split, Set<Long> installmentIds) {}

  /**
   * Spec §10 mode B: settles {@code amount} of the locked, active old loan out of the new loan's
   * disbursement, as a POSTED payment of method RENEWAL dated today, allocated oldest first and
   * split principal-first. The caller posts the RENEWAL_SETTLEMENT journal that refers to it and
   * refreshes the loan's cache.
   *
   * @param outstandingAfter the old loan's balance once the whole renewal is done (printed on the
   *     receipt)
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public RenewalCredit settleByRenewal(
      LoanAccount loan,
      BigDecimal amount,
      String newLoanNumber,
      BigDecimal outstandingAfter,
      AuthenticatedUser me) {
    requireActive(loan);
    LocalDate today = time.today();
    LoanState s = loanQueries.state(loan);
    Plan plan = plan(s, amount);
    BigDecimal before = loan.getTotalCollected();
    PrincipalFirst.Split split =
        PrincipalFirst.split(loan.totalPrincipal(), before, before.add(amount));
    CashAccounts.Account receivable = cashAccounts.byCode(AccountCodes.LOANS_RECEIVABLE);
    String receipt = numbers.nextInPeriod(NumberSequenceService.RECEIPT, today.format(RECEIPT_DAY));
    Payment payment =
        payments.save(
            Payment.post(
                new Payment.Draft(
                    receipt,
                    loan.getId(),
                    loan.getCustomerId(),
                    me.userId(),
                    null,
                    today,
                    time.now(),
                    amount,
                    PaymentMethod.RENEWAL,
                    newLoanNumber,
                    "Settled from the disbursement of " + newLoanNumber,
                    split.principal(),
                    split.interest(),
                    receivable.id(),
                    outstandingAfter,
                    null)));
    records.insertAllocations(payment.getId(), plan.amounts());
    Map<Long, Installment> rows =
        s.rows().stream().collect(Collectors.toMap(Installment::getId, Function.identity()));
    for (FifoAllocator.Take take : plan.takes()) {
      rows.get(take.installmentId()).allocate(take.amount(), today);
    }
    loan.applyCollection(amount, split.principal(), split.interest(), today, me.userId());
    return new RenewalCredit(payment, split, plan.amounts().keySet());
  }

  // ------------------------------------------------------------------ rules

  /**
   * Who may collect on the loan: {@code COLLECTION_RECORD_ANY} on every loan; otherwise daily loans
   * of currently assigned customers. Else 404, audited. Returns the caller's employee id (null for
   * an admin without an employee record).
   */
  private Long requireCollectable(LoanAccount loan, AuthenticatedUser me, ClientInfo client) {
    Long employeeId = scope.employeeIdOf(me).orElse(null);
    if (me.has(Permissions.COLLECTION_RECORD_ANY)) {
      return employeeId;
    }
    if (me.has(Permissions.COLLECTION_RECORD_ASSIGNED)
        && loan.getLoanType() == LoanType.DAILY
        && employeeId != null
        && assignments.isCurrentlyAssigned(employeeId, loan.getCustomerId())) {
      return employeeId;
    }
    audit.record(
        AuditEntry.of(AuditAction.ACCESS_DENIED_SCOPE)
            .actor(me.userId(), me.role())
            .entity("LOAN", loan.getLoanNumber())
            .after(Map.of("reason", "NOT_ASSIGNED", "action", "COLLECT"))
            .client(client)
            .build());
    throw new ScopeDeniedException("Loan");
  }

  private static void requireActive(LoanAccount loan) {
    if (loan.getStatus() != LoanStatus.ACTIVE) {
      throw new BusinessRuleException(
          "LOAN_NOT_ACTIVE",
          "This loan is " + loan.getStatus().name() + " and cannot accept collections");
    }
  }

  /** Spec §5 step 1: not in the future, not before disbursement; back-dating per Q-30. */
  private static LocalDate paymentDate(
      LocalDate requested,
      LoanAccount loan,
      LocalDate today,
      AuthenticatedUser me,
      CollectionPolicy policy) {
    LocalDate pd = requested == null ? today : requested;
    if (pd.isAfter(today)) {
      throw ValidationFailedException.of("paymentDate", "cannot be in the future");
    }
    if (pd.isBefore(loan.getDisbursementDate())) {
      throw ValidationFailedException.of("paymentDate", "cannot be before the disbursement date");
    }
    if (pd.isBefore(today)
        && !me.has(Permissions.COLLECTION_RECORD_ANY)
        && !policy.employeeBackdateAllowed()) {
      throw new BusinessRuleException(
          "BACKDATE_NOT_ALLOWED", "Collections can only be recorded for today");
    }
    return pd;
  }

  private static String backdateReason(String reason, LocalDate pd, LocalDate today) {
    String cleaned = Texts.clean(reason);
    if (pd.isBefore(today) && cleaned == null) {
      throw ValidationFailedException.of("backdateReason", "is required for a back-dated payment");
    }
    if (!pd.isBefore(today) && cleaned != null) {
      throw ValidationFailedException.of("backdateReason", "is only for a back-dated payment");
    }
    return cleaned;
  }

  /** FIFO allocation (spec §5.1); an amount above the outstanding balance is refused (Q-33). */
  static Plan plan(LoanState s, BigDecimal amount) {
    LoanAccount loan = s.loan();
    BigDecimal outstanding =
        loan.getTotalPayable()
            .subtract(loan.getTotalCollected())
            .subtract(loan.getInterestWaived())
            .subtract(loan.getPrincipalWrittenOff());
    List<FifoAllocator.OpenInstallment> open =
        s.rows().stream()
            .filter(i -> !i.isSuperseded() && i.remaining().signum() > 0)
            .sorted(
                Comparator.comparing(Installment::getDueDate).thenComparing(Installment::getSeq))
            .map(i ->
                new FifoAllocator.OpenInstallment(
                    i.getId(), i.getDueDate(), i.getSeq(), i.payable(), i.getAllocatedAmount()))
            .toList();
    BigDecimal openTotal =
        open.stream()
            .map(o -> o.expected().subtract(o.allocated()))
            .reduce(Amounts.ZERO, BigDecimal::add);
    BigDecimal limit = outstanding.min(openTotal);
    if (amount.compareTo(limit) > 0) {
      throw new BusinessRuleException(
          "PAYMENT_EXCEEDS_OUTSTANDING",
          "Amount is more than the total outstanding (" + Rupees.format(limit) + ")");
    }
    List<FifoAllocator.Take> takes = FifoAllocator.allocate(open, amount);
    Map<Long, BigDecimal> amounts = new LinkedHashMap<>();
    for (FifoAllocator.Take t : takes) {
      amounts.put(t.installmentId(), t.amount());
    }
    return new Plan(takes, amounts, outstanding);
  }

  private static List<AllocationLine> lines(LoanState s, Plan plan, LocalDate pd) {
    Map<Long, InstallmentSnapshot> byId =
        s.snapshots().stream()
            .collect(Collectors.toMap(InstallmentSnapshot::id, Function.identity()));
    List<AllocationLine> lines = new ArrayList<>();
    for (FifoAllocator.Take t : plan.takes()) {
      InstallmentSnapshot i = byId.get(t.installmentId());
      lines.add(
          new AllocationLine(
              i.seq(),
              i.versionNo(),
              i.dueDate(),
              t.amount(),
              CollectionQueryService.kind(i.dueDate(), pd),
              t.settles()));
    }
    return lines;
  }

  static CollectionPreview.Clears clears(List<AllocationLine> lines) {
    int arrearsCount = 0;
    int advanceCount = 0;
    BigDecimal arrears = Amounts.ZERO;
    BigDecimal today = Amounts.ZERO;
    BigDecimal advance = Amounts.ZERO;
    for (AllocationLine l : lines) {
      switch (l.kind()) {
        case "ARREARS" -> {
          arrearsCount++;
          arrears = arrears.add(l.amount());
        }
        case "DUE_TODAY" -> today = today.add(l.amount());
        default -> {
          advanceCount++;
          advance = advance.add(l.amount());
        }
      }
    }
    return new CollectionPreview.Clears(arrearsCount, arrears, today, advanceCount, advance);
  }

  /**
   * One sentence for the confirmation dialog, e.g. "Pays ₹100.00 of pending dues (1 day) and
   * ₹200.00 for today."
   */
  static String summary(
      LoanType type,
      CollectionPreview.Clears c,
      LocalDate pd,
      LocalDate today,
      BigDecimal arrearsAfter,
      boolean fullyPaid) {
    String unit = type == LoanType.DAILY ? "day" : "installment";
    List<String> parts = new ArrayList<>();
    if (c.arrearsAmount().signum() > 0) {
      parts.add(
          Rupees.format(c.arrearsAmount())
              + " of pending dues ("
              + count(c.arrearsInstallments(), unit)
              + ")");
    }
    if (c.dueTodayAmount().signum() > 0) {
      parts.add(
          Rupees.format(c.dueTodayAmount())
              + (pd.equals(today) ? " for today" : " for " + pd.format(DISPLAY_DATE)));
    }
    if (c.advanceAmount().signum() > 0) {
      parts.add(
          Rupees.format(c.advanceAmount())
              + " in advance ("
              + count(c.advanceInstallments(), unit)
              + ")");
    }
    StringBuilder text = new StringBuilder("Pays ");
    for (int i = 0; i < parts.size(); i++) {
      if (i > 0) {
        text.append(i == parts.size() - 1 ? " and " : ", ");
      }
      text.append(parts.get(i));
    }
    text.append('.');
    if (fullyPaid) {
      text.append(" The loan will be fully paid.");
    } else if (arrearsAfter.signum() > 0) {
      text.append(' ').append(Rupees.format(arrearsAfter)).append(" stays pending.");
    }
    return text.toString();
  }

  private static String count(int n, String unit) {
    return n + " " + unit + (n == 1 ? "" : "s");
  }
}
