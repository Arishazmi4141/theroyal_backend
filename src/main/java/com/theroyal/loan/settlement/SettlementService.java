package com.theroyal.loan.settlement;

import com.theroyal.accounting.entity.AccountCodes;
import com.theroyal.accounting.entity.JournalType;
import com.theroyal.accounting.service.LedgerPostingService;
import com.theroyal.accounting.service.Posting;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.collection.dto.CollectionRequest;
import com.theroyal.collection.dto.CollectionResult;
import com.theroyal.collection.repository.PaymentRecords;
import com.theroyal.collection.service.CollectionService;
import com.theroyal.collection.service.LoanCacheRefresher;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.common.money.Rupees;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.loan.calculation.InstallmentWaivers;
import com.theroyal.loan.calculation.LoanPosition;
import com.theroyal.loan.calculation.SettlementCalculator;
import com.theroyal.loan.entity.Installment;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.entity.LoanAdjustment;
import com.theroyal.loan.entity.LoanStatus;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.repository.LoanAdjustmentRepository;
import com.theroyal.loan.service.LoanLinks;
import com.theroyal.loan.service.LoanPermissions;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.loan.service.LoanQueryService.LoanState;
import com.theroyal.notification.entity.NotificationType;
import com.theroyal.notification.service.NotificationService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.topup.service.TopupService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The end of a loan (spec §11-12, CLAUDE.md §5.3 steps 8-9 and §5.6), admin only:
 *
 * <ul>
 *   <li><b>Settlement quote</b> and <b>settlement</b>: an amount up to the outstanding balance is
 *       collected like any payment; if it covers the principal still owed, the remaining contract
 *       interest is waived as a SETTLEMENT_DISCOUNT; otherwise the principal shortfall needs a
 *       write-off.
 *   <li><b>Interest waiver</b>: forgives contract interest still owed (INTEREST_WAIVER, memo only).
 *   <li><b>Write-off</b>: the principal still owed becomes bad debt (WRITE_OFF journal, Dr 5100 /
 *       Cr 1200) and the interest still owed is waived; the loan becomes WRITTEN_OFF.
 *   <li><b>Closure</b>: an ACTIVE loan with nothing left to pay becomes CLOSED (never automatic).
 * </ul>
 *
 * Waivers are spread over the open installments latest due first (D-75); the database checks at
 * commit that the loan, its installments, its adjustments and its write-off journal agree.
 */
@Service
public class SettlementService {

  public static final String SETTLE_ENDPOINT = "POST /api/v1/loans/{loanNumber}/settle";
  public static final String WAIVER_ENDPOINT = "POST /api/v1/loans/{loanNumber}/waivers";
  public static final String WRITE_OFF_ENDPOINT = "POST /api/v1/loans/{loanNumber}/write-off";

  private final LoanAccountRepository loans;
  private final LoanAdjustmentRepository adjustments;
  private final LoanQueryService loanQueries;
  private final CollectionService collections;
  private final LoanCacheRefresher refresher;
  private final TopupService topups;
  private final LedgerPostingService ledger;
  private final PaymentRecords records;
  private final NotificationService notifications;
  private final IdempotencyService idempotency;
  private final AuditService audit;
  private final BusinessTime time;

  public SettlementService(
      LoanAccountRepository loans,
      LoanAdjustmentRepository adjustments,
      LoanQueryService loanQueries,
      CollectionService collections,
      LoanCacheRefresher refresher,
      TopupService topups,
      LedgerPostingService ledger,
      PaymentRecords records,
      NotificationService notifications,
      IdempotencyService idempotency,
      AuditService audit,
      BusinessTime time) {
    this.loans = loans;
    this.adjustments = adjustments;
    this.loanQueries = loanQueries;
    this.collections = collections;
    this.refresher = refresher;
    this.topups = topups;
    this.ledger = ledger;
    this.records = records;
    this.notifications = notifications;
    this.idempotency = idempotency;
    this.audit = audit;
    this.time = time;
  }

  // ------------------------------------------------------------------ quote

  /** What is owed today and, with {@code amount}, what settling for it would do. */
  @Transactional(readOnly = true)
  public SettlementQuote quote(String loanNumber, BigDecimal amount, AuthenticatedUser me) {
    LoanAccount loan =
        loans.findByLoanNumber(loanNumber).orElseThrow(() -> new NotFoundException("Loan"));
    LoanPermissions.requireManage(loan, me);
    LoanPosition p = loanQueries.position(loan, time.today());
    SettlementQuote.Proposal proposal = null;
    if (amount != null) {
      requireActive(loan, "settled");
      SettlementCalculator.Outcome o = outcome(loan, p, amount);
      proposal =
          new SettlementQuote.Proposal(
              o.amount(),
              o.principalPortion(),
              o.interestPortion(),
              o.discount(),
              o.writeOffRequired(),
              o.interestLeft(),
              o.settlesInFull(),
              summary(o));
    }
    return new SettlementQuote(
        loan.getLoanNumber(),
        loan.getLoanType().name(),
        loan.getStatus().name(),
        p.asOf(),
        p.totalOutstanding(),
        p.principalOutstanding(),
        p.interestOutstanding(),
        p.arrears(),
        loan.isReadyToClose(),
        records.hasPendingReversalRequest(loan.getId()),
        proposal);
  }

  // ------------------------------------------------------------------ settle

  /** Collects the settlement amount and waives the rest of the interest, once per key. */
  @Transactional
  public IdempotencyService.Result settle(
      String loanNumber,
      SettleRequest r,
      UUID idempotencyKey,
      AuthenticatedUser me,
      ClientInfo client) {
    LoanAccount loan = lock(loanNumber, me);
    return idempotency.execute(
        me.userId(),
        idempotencyKey,
        SETTLE_ENDPOINT,
        request(loanNumber, r),
        () -> doSettle(loan, r, me, client));
  }

  private SettleResult doSettle(
      LoanAccount loan, SettleRequest r, AuthenticatedUser me, ClientInfo client) {
    requireActive(loan, "settled");
    LocalDate today = time.today();
    String reason = Texts.clean(r.reason());
    LoanPosition before = loanQueries.position(loan, today);
    SettlementCalculator.Outcome o = outcome(loan, before, r.amount());
    if (r.closeAfter() && !o.settlesInFull()) {
      throw shortfall(o.writeOffRequired());
    }
    if (r.closeAfter()) {
      requireNoPendingReversal(loan, "closing");
    }

    CollectionResult paid =
        collections.recordWithin(
            loan,
            new CollectionRequest(
                loan.getLoanNumber(),
                r.amount(),
                r.method(),
                r.referenceNo(),
                r.notes(),
                null,
                null),
            me,
            client);
    Set<Long> touched = new HashSet<>();
    if (o.discount().signum() > 0) {
      touched.addAll(
          waive(
              loan,
              o.discount(),
              LoanAdjustment.Type.SETTLEMENT_DISCOUNT,
              reason,
              "Settlement discount",
              me));
      loan.waiveInterest(o.discount(), me.userId());
    }
    if (r.closeAfter()) {
      loan.close(reason, time.now(), me.userId());
      topups.cancelOpen(loan, "Loan " + loan.getLoanNumber() + " closed", me);
    }
    refresher.refresh(loan, touched, today);
    announceIfReady(loan);

    Map<String, Object> details = new LinkedHashMap<>();
    details.put("loanNumber", loan.getLoanNumber());
    details.put("amount", o.amount().toPlainString());
    details.put("receiptNumber", paid.receipt().receiptNumber());
    details.put("outstandingBefore", before.totalOutstanding().toPlainString());
    details.put("principalPortion", o.principalPortion().toPlainString());
    details.put("interestPortion", o.interestPortion().toPlainString());
    details.put("discount", o.discount().toPlainString());
    details.put("writeOffRequired", o.writeOffRequired().toPlainString());
    details.put("closed", r.closeAfter());
    details.put("reason", reason);
    record(AuditAction.LOAN_SETTLED, loan, details, me, client);
    if (r.closeAfter()) {
      recordClosure(loan, reason, me, client);
    }
    return new SettleResult(
        paid.receipt(),
        o.principalPortion(),
        o.interestPortion(),
        o.discount(),
        o.writeOffRequired(),
        r.closeAfter(),
        loanQueries.adminView(loan));
  }

  // ------------------------------------------------------------------ waiver

  /** Waives contract interest still owed, once per key. */
  @Transactional
  public IdempotencyService.Result waiveInterest(
      String loanNumber,
      WaiverRequest r,
      UUID idempotencyKey,
      AuthenticatedUser me,
      ClientInfo client) {
    LoanAccount loan = lock(loanNumber, me);
    return idempotency.execute(
        me.userId(),
        idempotencyKey,
        WAIVER_ENDPOINT,
        request(loanNumber, r),
        () -> doWaive(loan, r, me, client));
  }

  private WaiverResult doWaive(
      LoanAccount loan, WaiverRequest r, AuthenticatedUser me, ClientInfo client) {
    requireActive(loan, "given a waiver");
    LocalDate today = time.today();
    String reason = Texts.clean(r.reason());
    BigDecimal amount = r.amount().setScale(2);
    LoanPosition before = loanQueries.position(loan, today);
    if (amount.compareTo(before.interestOutstanding()) > 0) {
      throw new BusinessRuleException(
          "WAIVER_EXCEEDS_INTEREST",
          "Only contract interest can be waived: "
              + Rupees.format(before.interestOutstanding())
              + " is still owed");
    }
    Set<Long> touched =
        waive(loan, amount, LoanAdjustment.Type.INTEREST_WAIVER, reason, "Interest waiver", me);
    loan.waiveInterest(amount, me.userId());
    refresher.refresh(loan, touched, today);
    announceIfReady(loan);

    Map<String, Object> details = new LinkedHashMap<>();
    details.put("loanNumber", loan.getLoanNumber());
    details.put("amount", amount.toPlainString());
    details.put("interestOutstandingBefore", before.interestOutstanding().toPlainString());
    details.put("outstandingAfter", loan.getTotalOutstanding().toPlainString());
    details.put("reason", reason);
    record(AuditAction.INTEREST_WAIVED, loan, details, me, client);
    return new WaiverResult(amount, loanQueries.adminView(loan));
  }

  // ------------------------------------------------------------------ write-off

  /** Writes the loan off, once per key. */
  @Transactional
  public IdempotencyService.Result writeOff(
      String loanNumber,
      WriteOffRequest r,
      UUID idempotencyKey,
      AuthenticatedUser me,
      ClientInfo client) {
    LoanAccount loan = lock(loanNumber, me);
    return idempotency.execute(
        me.userId(),
        idempotencyKey,
        WRITE_OFF_ENDPOINT,
        request(loanNumber, r),
        () -> doWriteOff(loan, r, me, client));
  }

  private WriteOffResult doWriteOff(
      LoanAccount loan, WriteOffRequest r, AuthenticatedUser me, ClientInfo client) {
    requireActive(loan, "written off");
    requireNoPendingReversal(loan, "writing it off");
    LocalDate today = time.today();
    String reason = Texts.clean(r.reason());
    LoanPosition p = loanQueries.position(loan, today);
    BigDecimal principal = p.principalOutstanding();
    BigDecimal interest = p.interestOutstanding();
    if (principal.signum() == 0) {
      throw new BusinessRuleException(
          "NO_PRINCIPAL_OUTSTANDING",
          "The principal is fully recovered: waive the interest still owed and close the loan"
              + " instead");
    }

    Set<Long> touched = new HashSet<>();
    if (interest.signum() > 0) {
      touched.addAll(
          waive(
              loan,
              interest,
              LoanAdjustment.Type.INTEREST_WAIVER,
              reason,
              "Interest waived on write-off",
              me));
    }
    adjustments.save(
        new LoanAdjustment(
            loan.getId(), LoanAdjustment.Type.WRITE_OFF, principal, reason, null, me.userId()));
    String journalNo =
        ledger
            .post(
                Posting.builder(
                        JournalType.WRITE_OFF, today, "Write-off of " + loan.getLoanNumber())
                    .loan(loan.getId())
                    .actor(me.userId())
                    .debit(AccountCodes.BAD_DEBT, loan.getId(), principal)
                    .credit(AccountCodes.LOANS_RECEIVABLE, loan.getId(), principal)
                    .build())
            .journalNo();
    loan.writeOff(principal, interest, time.now(), me.userId());
    topups.cancelOpen(loan, "Loan " + loan.getLoanNumber() + " written off", me);
    refresher.refresh(loan, touched, today);

    Map<String, Object> details = new LinkedHashMap<>();
    details.put("loanNumber", loan.getLoanNumber());
    details.put("principalWrittenOff", principal.toPlainString());
    details.put("interestWaived", interest.toPlainString());
    details.put("arrearsAtWriteOff", p.arrears().toPlainString());
    details.put("daysPastDue", p.daysPastDue());
    details.put("journalNo", journalNo);
    details.put("reason", reason);
    record(AuditAction.LOAN_WRITTEN_OFF, loan, details, me, client);
    return new WriteOffResult(principal, interest, journalNo, loanQueries.adminView(loan));
  }

  // ------------------------------------------------------------------ close

  /**
   * Closes a fully paid loan. Not a money movement, so no idempotency key: a second call finds the
   * loan CLOSED and is refused.
   */
  @Transactional
  public Object close(String loanNumber, CloseRequest r, AuthenticatedUser me, ClientInfo client) {
    LoanAccount loan = lock(loanNumber, me);
    if (loan.getStatus() != LoanStatus.ACTIVE) {
      throw new BusinessRuleException(
          "CLOSURE_NOT_ALLOWED", "This loan is " + loan.getStatus().name());
    }
    LoanPosition p = loanQueries.position(loan, time.today());
    if (p.totalOutstanding().signum() != 0) {
      String next =
          p.principalOutstanding().signum() > 0
              ? "collect it, settle it or write the loan off"
              : "collect it or waive the interest still owed";
      throw new BusinessRuleException(
          "CLOSURE_NOT_ALLOWED",
          Rupees.format(p.totalOutstanding()) + " is still outstanding: " + next + " first");
    }
    requireNoPendingReversal(loan, "closing");
    String note = r == null ? null : Texts.cleanMultiline(r.note());
    loan.close(note, time.now(), me.userId());
    topups.cancelOpen(loan, "Loan " + loan.getLoanNumber() + " closed", me);
    loans.flush();
    recordClosure(loan, note, me, client);
    return loanQueries.adminView(loan);
  }

  // ------------------------------------------------------------------ helpers

  /**
   * Spreads a waiver over the open installments (latest due first) and records the adjustment; the
   * caller updates the loan's own total. Returns the touched installments.
   */
  private Set<Long> waive(
      LoanAccount loan,
      BigDecimal amount,
      LoanAdjustment.Type type,
      String reason,
      String label,
      AuthenticatedUser me) {
    LocalDate today = time.today();
    LoanState state = loanQueries.state(loan);
    Map<Long, Installment> rows =
        state.rows().stream().collect(Collectors.toMap(Installment::getId, Function.identity()));
    Map<Long, BigDecimal> spread = InstallmentWaivers.spread(state.snapshots(), amount);
    for (Map.Entry<Long, BigDecimal> w : spread.entrySet()) {
      rows.get(w.getKey()).waive(w.getValue(), label + ": " + reason, today);
    }
    adjustments.save(new LoanAdjustment(loan.getId(), type, amount, reason, null, me.userId()));
    return spread.keySet();
  }

  private SettlementCalculator.Outcome outcome(
      LoanAccount loan, LoanPosition p, BigDecimal amount) {
    BigDecimal a = amount.setScale(2);
    if (a.compareTo(p.totalOutstanding()) > 0) {
      throw new BusinessRuleException(
          "PAYMENT_EXCEEDS_OUTSTANDING",
          "Amount is more than the total outstanding ("
              + Rupees.format(p.totalOutstanding())
              + ")");
    }
    if (a.signum() <= 0) {
      throw new BusinessRuleException("NOTHING_TO_SETTLE", "The settlement amount must be > 0");
    }
    return SettlementCalculator.settle(loan.totalPrincipal(), loan.getTotalCollected(), p, a);
  }

  /** One sentence for the confirmation dialog. */
  static String summary(SettlementCalculator.Outcome o) {
    StringBuilder s =
        new StringBuilder("Collects ")
            .append(Rupees.format(o.amount()))
            .append(" (")
            .append(Rupees.format(o.principalPortion()))
            .append(" principal, ")
            .append(Rupees.format(o.interestPortion()))
            .append(" interest).");
    if (!o.settlesInFull()) {
      s.append(' ')
          .append(Rupees.format(o.writeOffRequired()))
          .append(" of principal stays unpaid and needs a write-off before the loan can end.");
    } else if (o.discount().signum() > 0) {
      s.append(" Waives ")
          .append(Rupees.format(o.discount()))
          .append(" of interest; the loan is then fully settled.");
    } else {
      s.append(" The loan is then fully paid.");
    }
    return s.toString();
  }

  private LoanAccount lock(String loanNumber, AuthenticatedUser me) {
    LoanAccount loan =
        loans
            .findByLoanNumberForUpdate(loanNumber)
            .orElseThrow(() -> new NotFoundException("Loan"));
    LoanPermissions.requireManage(loan, me);
    return loan;
  }

  private static void requireActive(LoanAccount loan, String what) {
    if (loan.getStatus() != LoanStatus.ACTIVE) {
      throw new BusinessRuleException(
          "LOAN_NOT_ACTIVE", "This loan is " + loan.getStatus().name() + " and cannot be " + what);
    }
  }

  private void requireNoPendingReversal(LoanAccount loan, String doing) {
    if (records.hasPendingReversalRequest(loan.getId())) {
      throw new BusinessRuleException(
          "PENDING_REVERSAL_REQUEST",
          "Decide the pending reversal request on this loan before " + doing + " it");
    }
  }

  private static BusinessRuleException shortfall(BigDecimal principal) {
    return new BusinessRuleException(
        "PRINCIPAL_SHORTFALL_REQUIRES_WRITEOFF",
        "This amount leaves "
            + Rupees.format(principal)
            + " of principal unpaid: the loan can only end with a write-off of it");
  }

  /** Other admins see the loan is fully paid and waiting for the closure. */
  private void announceIfReady(LoanAccount loan) {
    if (loan.isReadyToClose()) {
      notifications.notifyAdmins(
          NotificationType.READY_TO_CLOSE,
          "Loan " + loan.getLoanNumber() + " is fully settled",
          "Outstanding is ₹0.00. Confirm the closure.",
          LoanLinks.admin(loan.getLoanType(), loan.getLoanNumber()));
    }
  }

  private void recordClosure(
      LoanAccount loan, String note, AuthenticatedUser me, ClientInfo client) {
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("loanNumber", loan.getLoanNumber());
    details.put("totalPayable", loan.getTotalPayable().toPlainString());
    details.put("totalCollected", loan.getTotalCollected().toPlainString());
    details.put("interestWaived", loan.getInterestWaived().toPlainString());
    details.put("note", note);
    record(AuditAction.LOAN_CLOSED, loan, details, me, client);
  }

  private void record(
      AuditAction action,
      LoanAccount loan,
      Map<String, Object> details,
      AuthenticatedUser me,
      ClientInfo client) {
    audit.record(
        AuditEntry.of(action)
            .actor(me.userId(), me.role())
            .entity("LOAN", loan.getLoanNumber())
            .after(details)
            .client(client)
            .build());
  }

  private static Map<String, Object> request(String loanNumber, Object body) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("loanNumber", loanNumber);
    m.put("body", body);
    return m;
  }
}
