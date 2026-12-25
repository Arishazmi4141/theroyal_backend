package com.theroyal.renewal.service;

import com.theroyal.accounting.entity.AccountCodes;
import com.theroyal.accounting.entity.JournalType;
import com.theroyal.accounting.service.LedgerPostingService;
import com.theroyal.accounting.service.Posting;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.collection.repository.PaymentRecords;
import com.theroyal.collection.service.CollectionService;
import com.theroyal.collection.service.LoanCacheRefresher;
import com.theroyal.common.api.ApiErrorResponse.FieldDetail;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.ConflictException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.common.money.Rupees;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.customer.entity.Customer;
import com.theroyal.customer.repository.CustomerRepository;
import com.theroyal.loan.calculation.Amounts;
import com.theroyal.loan.calculation.InstallmentWaivers;
import com.theroyal.loan.calculation.LoanPosition;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.calculation.PrincipalFirst;
import com.theroyal.loan.daily.DailyLoanService;
import com.theroyal.loan.entity.Installment;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.entity.LoanAdjustment;
import com.theroyal.loan.entity.LoanStatus;
import com.theroyal.loan.monthly.MonthlyLoanService;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.repository.LoanAdjustmentRepository;
import com.theroyal.loan.service.LoanOrigination;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.loan.service.LoanQueryService.LoanState;
import com.theroyal.loan.service.PlannedLoan;
import com.theroyal.loan.weekly.WeeklyLoanService;
import com.theroyal.renewal.dto.RenewalPreview;
import com.theroyal.renewal.dto.RenewalRequest;
import com.theroyal.renewal.dto.RenewalResponse;
import com.theroyal.renewal.dto.RenewalResult;
import com.theroyal.renewal.entity.LoanRenewal;
import com.theroyal.renewal.entity.RenewalMode;
import com.theroyal.renewal.repository.LoanRenewalRepository;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.topup.service.TopupService;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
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
 * Renewals (spec §10, CLAUDE.md §5.4, A-20, REN-01..03). The new loan is planned by its type's own
 * service, so it follows exactly the rules of a new loan, and is opened in the same transaction:
 *
 * <ul>
 *   <li>SETTLE_AND_NEW: the old loan has nothing left to pay (ACTIVE at ₹0, or CLOSED); the new
 *       loan is disbursed in full with its own DISBURSEMENT journal.
 *   <li>CARRY_FORWARD: the old loan's outstanding less an optional interest waiver is settled out
 *       of the new loan's disbursement as a non-cash RENEWAL payment; one RENEWAL_SETTLEMENT
 *       journal debits the new receivable and credits cash (net cash only), the old receivable and
 *       interest income (principal first).
 * </ul>
 *
 * The old loan's schedule, payments and calendar stay as they are; an ACTIVE old loan becomes
 * RENEWED. A loan is renewed at most once.
 */
@Service
public class RenewalService {

  public static final String ENDPOINT = "POST /api/v1/loans/{loanNumber}/renewal";

  /** Everything decided for a renewal; shared by preview and execution. */
  private record Plan(
      LoanAccount old,
      LoanState oldState,
      LoanPosition oldPosition,
      RenewalMode mode,
      BigDecimal waiver,
      BigDecimal carried,
      BigDecimal netCash,
      PrincipalFirst.Split split,
      PlannedLoan newLoan,
      String typeField) {}

  private final LoanAccountRepository loans;
  private final CustomerRepository customers;
  private final LoanRenewalRepository renewals;
  private final LoanAdjustmentRepository adjustments;
  private final LoanQueryService loanQueries;
  private final LoanOrigination origination;
  private final DailyLoanService daily;
  private final WeeklyLoanService weekly;
  private final MonthlyLoanService monthly;
  private final CollectionService collections;
  private final LoanCacheRefresher refresher;
  private final TopupService topups;
  private final LedgerPostingService ledger;
  private final PaymentRecords records;
  private final IdempotencyService idempotency;
  private final AuditService audit;
  private final BusinessTime time;

  public RenewalService(
      LoanAccountRepository loans,
      CustomerRepository customers,
      LoanRenewalRepository renewals,
      LoanAdjustmentRepository adjustments,
      LoanQueryService loanQueries,
      LoanOrigination origination,
      DailyLoanService daily,
      WeeklyLoanService weekly,
      MonthlyLoanService monthly,
      CollectionService collections,
      LoanCacheRefresher refresher,
      TopupService topups,
      LedgerPostingService ledger,
      PaymentRecords records,
      IdempotencyService idempotency,
      AuditService audit,
      BusinessTime time) {
    this.loans = loans;
    this.customers = customers;
    this.renewals = renewals;
    this.adjustments = adjustments;
    this.loanQueries = loanQueries;
    this.origination = origination;
    this.daily = daily;
    this.weekly = weekly;
    this.monthly = monthly;
    this.collections = collections;
    this.refresher = refresher;
    this.topups = topups;
    this.ledger = ledger;
    this.records = records;
    this.idempotency = idempotency;
    this.audit = audit;
    this.time = time;
  }

  // ------------------------------------------------------------------ preview / execute

  @Transactional(readOnly = true)
  public RenewalPreview preview(String loanNumber, RenewalRequest r) {
    LoanAccount old =
        loans.findByLoanNumber(loanNumber).orElseThrow(() -> new NotFoundException("Loan"));
    Customer customer = customers.findById(old.getCustomerId()).orElseThrow();
    Plan plan = plan(old, customer, r);
    LoanPosition p = plan.oldPosition();
    return new RenewalPreview(
        plan.mode().name(),
        new RenewalPreview.OldLoan(
            old.getLoanNumber(),
            old.getLoanType().name(),
            old.getStatus().name(),
            p.totalOutstanding(),
            p.principalOutstanding(),
            p.interestOutstanding(),
            p.arrears()),
        plan.waiver(),
        plan.carried(),
        plan.netCash(),
        plan.split().principal(),
        plan.split().interest(),
        plan.newLoan().preview());
  }

  /** Renews exactly once per idempotency key. */
  @Transactional
  public IdempotencyService.Result renew(
      String loanNumber,
      RenewalRequest r,
      UUID idempotencyKey,
      AuthenticatedUser me,
      ClientInfo client) {
    LoanAccount old =
        loans
            .findByLoanNumberForUpdate(loanNumber)
            .orElseThrow(() -> new NotFoundException("Loan"));
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("loanNumber", loanNumber);
    request.put("body", r);
    return idempotency.execute(
        me.userId(), idempotencyKey, ENDPOINT, request, () -> doRenew(old, r, me, client));
  }

  private RenewalResult doRenew(
      LoanAccount old, RenewalRequest r, AuthenticatedUser me, ClientInfo client) {
    Customer customer =
        customers
            .findByPublicIdForUpdate(customerOf(old).getPublicId())
            .orElseThrow(() -> new NotFoundException("Customer"));
    Plan plan = plan(old, customer, r);
    LoanOrigination.requireAcknowledged(
        plan.newLoan().warnings(), acknowledged(r, old.getLoanType()));
    LocalDate today = time.today();
    Instant now = time.now();
    String reason = Texts.clean(r.reason());
    boolean carry = plan.mode() == RenewalMode.CARRY_FORWARD;

    LoanOrigination.Opened opened =
        origination.open(
            plan.newLoan().opening().renewing(old.getLoanNumber(), plan.mode().name(), !carry),
            me,
            client);
    LoanAccount fresh = opened.loan();
    plan.newLoan().afterOpen().run(fresh, me, client);

    Set<Long> touched = new HashSet<>();
    CollectionService.RenewalCredit credit = null;
    String journalNo = opened.journalNo();
    if (carry) {
      if (plan.carried().signum() > 0) {
        credit =
            collections.settleByRenewal(
                old, plan.carried(), fresh.getLoanNumber(), Amounts.ZERO, me);
        touched.addAll(credit.installmentIds());
      }
    }
    LoanRenewal renewal =
        renewals.saveAndFlush(
            new LoanRenewal(
                old.getId(),
                fresh.getId(),
                today,
                plan.mode(),
                new LoanRenewal.Amounts(
                    carry ? plan.oldPosition().totalOutstanding() : Amounts.ZERO,
                    plan.waiver(),
                    plan.carried(),
                    plan.netCash()),
                credit == null ? null : credit.payment().getId(),
                reason,
                me.userId()));
    if (plan.waiver().signum() > 0) {
      String note = "Interest waived on renewal into " + fresh.getLoanNumber();
      LoanState state = loanQueries.state(old);
      Map<Long, Installment> rows =
          state.rows().stream().collect(Collectors.toMap(Installment::getId, Function.identity()));
      for (Map.Entry<Long, BigDecimal> w :
          InstallmentWaivers.spread(state.snapshots(), plan.waiver()).entrySet()) {
        rows.get(w.getKey()).waive(w.getValue(), note, today);
        touched.add(w.getKey());
      }
      old.waiveInterest(plan.waiver(), me.userId());
      adjustments.save(
          new LoanAdjustment(
              old.getId(),
              LoanAdjustment.Type.INTEREST_WAIVER,
              plan.waiver(),
              reason,
              renewal.getId(),
              me.userId()));
    }
    if (carry) {
      journalNo =
          ledger
              .post(
                  Posting.builder(
                          JournalType.RENEWAL_SETTLEMENT,
                          today,
                          "Renewal of " + old.getLoanNumber() + " into " + fresh.getLoanNumber())
                      .loan(fresh.getId())
                      .payment(credit == null ? null : credit.payment().getId())
                      .renewal(renewal.getId())
                      .actor(me.userId())
                      .debit(
                          AccountCodes.LOANS_RECEIVABLE,
                          fresh.getId(),
                          fresh.getOriginalPrincipal())
                      .credit(
                          LoanOrigination.cashAccount(fresh.getDisbursementMethod()),
                          null,
                          plan.netCash())
                      .credit(
                          AccountCodes.LOANS_RECEIVABLE,
                          old.getId(),
                          credit == null ? Amounts.ZERO : credit.split().principal())
                      .credit(
                          AccountCodes.INTEREST_INCOME,
                          old.getId(),
                          credit == null ? Amounts.ZERO : credit.split().interest())
                      .build())
              .journalNo();
    }
    if (old.getStatus() == LoanStatus.ACTIVE) {
      loans.flush();
      old.markRenewed(fresh.getLoanNumber(), now, me.userId());
    }
    topups.cancelOpen(old, "Loan renewed into " + fresh.getLoanNumber(), me);
    refresher.refresh(old, touched, today);

    Map<String, Object> details = new LinkedHashMap<>();
    details.put("renewalId", renewal.getPublicId().toString());
    details.put("mode", plan.mode().name());
    details.put("newLoanNumber", fresh.getLoanNumber());
    details.put("oldOutstanding", renewal.getOldOutstanding().toPlainString());
    details.put("waivedAmount", plan.waiver().toPlainString());
    details.put("carriedForwardAmount", plan.carried().toPlainString());
    details.put("netCashDisbursed", plan.netCash().toPlainString());
    details.put("principalRecovered", plan.split().principal().toPlainString());
    details.put("interestRealizedViaRenewal", plan.split().interest().toPlainString());
    details.put("settlementReceipt", credit == null ? null : credit.payment().getReceiptNumber());
    details.put("journalNo", journalNo);
    details.put("reason", reason);
    audit.record(
        AuditEntry.of(AuditAction.LOAN_RENEWED)
            .actor(me.userId(), me.role())
            .entity("LOAN", old.getLoanNumber())
            .after(details)
            .client(client)
            .build());
    return new RenewalResult(
        responses(List.of(renewal)).get(0),
        loanQueries.adminView(old),
        loanQueries.adminView(fresh),
        journalNo);
  }

  // ------------------------------------------------------------------ reads

  @Transactional(readOnly = true)
  public Page<RenewalResponse> list(
      LocalDate from,
      LocalDate to,
      RenewalMode mode,
      String loanNumber,
      UUID customerId,
      Pageable pageable) {
    LocalDate f = from != null ? from : LocalDate.of(2000, 1, 1);
    LocalDate t = to != null ? to : LocalDate.of(9999, 12, 31);
    if (t.isBefore(f)) {
      throw ValidationFailedException.of("to", "must not be before 'from'");
    }
    Long loanId = null;
    if (loanNumber != null && !loanNumber.isBlank()) {
      loanId = loanQueries.loanId(loanNumber.strip());
      if (loanId == null) {
        return Page.empty(pageable);
      }
    }
    Long customer = null;
    if (customerId != null) {
      customer = customers.findByPublicId(customerId).map(c -> c.getId()).orElse(null);
      if (customer == null) {
        return Page.empty(pageable);
      }
    }
    Page<LoanRenewal> page = renewals.search(f, t, mode, loanId, customer, pageable);
    return new PageImpl<>(responses(page.getContent()), pageable, page.getTotalElements());
  }

  // ------------------------------------------------------------------ planning

  private Plan plan(LoanAccount old, Customer customer, RenewalRequest r) {
    String typeField = old.getLoanType().name().toLowerCase(java.util.Locale.ROOT);
    requireTermsOfType(r, old.getLoanType(), typeField);
    if (renewals.existsByOldLoanId(old.getId())) {
      throw new ConflictException(
          "ALREADY_RENEWED", "Loan " + old.getLoanNumber() + " has already been renewed");
    }
    if (records.hasPendingReversalRequest(old.getId())) {
      throw new BusinessRuleException(
          "PENDING_REVERSAL_REQUEST",
          "Decide the pending reversal request on this loan before renewing it");
    }
    LocalDate today = time.today();
    LoanState state = loanQueries.state(old);
    LoanPosition position = loanQueries.position(state, today);
    BigDecimal waiver = r.interestWaiver() == null ? Amounts.ZERO : r.interestWaiver().setScale(2);
    BigDecimal carried = Amounts.ZERO;
    List<FieldDetail> errors = new ArrayList<>();

    if (r.mode() == RenewalMode.SETTLE_AND_NEW) {
      if (waiver.signum() > 0) {
        errors.add(new FieldDetail("interestWaiver", "is only for a carry-forward renewal"));
      }
      boolean settled =
          old.getStatus() == LoanStatus.CLOSED
              || (old.getStatus() == LoanStatus.ACTIVE
                  && position.totalOutstanding().signum() == 0);
      if (!settled) {
        requireRenewableStatus(old);
        throw new BusinessRuleException(
            "OUTSTANDING_NOT_SETTLED",
            "The loan still has "
                + Rupees.format(position.totalOutstanding())
                + " outstanding: collect it first, or renew with carry-forward");
      }
    } else {
      requireRenewableStatus(old);
      if (old.getStatus() != LoanStatus.ACTIVE) {
        throw new BusinessRuleException(
            "LOAN_NOT_ACTIVE", "Only an active loan's dues can be carried forward");
      }
      if (position.totalOutstanding().signum() == 0) {
        throw new BusinessRuleException(
            "NOTHING_TO_CARRY",
            "The loan has nothing outstanding: renew it with settle-and-new instead");
      }
      if (waiver.compareTo(position.interestOutstanding()) > 0) {
        errors.add(
            new FieldDetail(
                "interestWaiver",
                "must not exceed the interest still owed ("
                    + Rupees.format(position.interestOutstanding())
                    + ")"));
      }
      carried = position.totalOutstanding().subtract(waiver).max(Amounts.ZERO);
    }
    if (!errors.isEmpty()) {
      throw new ValidationFailedException(errors);
    }

    PlannedLoan planned = planNewLoan(r, old, customer, typeField);
    BigDecimal principal = planned.opening().contract().principal();
    if (principal.compareTo(carried) < 0) {
      throw ValidationFailedException.of(
          typeField + ".principal",
          "must be at least the carried-forward amount (" + Rupees.format(carried) + ")");
    }
    BigDecimal netCash =
        r.mode() == RenewalMode.CARRY_FORWARD ? principal.subtract(carried) : principal;
    PrincipalFirst.Split split =
        PrincipalFirst.split(
            old.totalPrincipal(), old.getTotalCollected(), old.getTotalCollected().add(carried));
    return new Plan(
        old, state, position, r.mode(), waiver, carried, netCash, split, planned, typeField);
  }

  /** The new loan, planned by its type's service; its field errors are prefixed with the type. */
  private PlannedLoan planNewLoan(
      RenewalRequest r, LoanAccount old, Customer customer, String typeField) {
    UUID customerId =
        switch (old.getLoanType()) {
          case DAILY -> r.daily().customerId();
          case WEEKLY -> r.weekly().customerId();
          case MONTHLY -> r.monthly().customerId();
        };
    if (!customer.getPublicId().equals(customerId)) {
      throw ValidationFailedException.of(
          typeField + ".customerId", "must be the customer of loan " + old.getLoanNumber());
    }
    try {
      return switch (old.getLoanType()) {
        case DAILY -> daily.planned(r.daily(), customer, old);
        case WEEKLY -> weekly.planned(r.weekly(), customer, old);
        case MONTHLY -> monthly.planned(r.monthly(), customer, old);
      };
    } catch (ValidationFailedException e) {
      throw new ValidationFailedException(
          e.details().stream()
              .map(d -> new FieldDetail(typeField + "." + d.field(), d.message()))
              .toList());
    }
  }

  private static void requireTermsOfType(RenewalRequest r, LoanType type, String typeField) {
    List<FieldDetail> errors = new ArrayList<>();
    Map<LoanType, Object> given = new LinkedHashMap<>();
    given.put(LoanType.DAILY, r.daily());
    given.put(LoanType.WEEKLY, r.weekly());
    given.put(LoanType.MONTHLY, r.monthly());
    for (Map.Entry<LoanType, Object> e : given.entrySet()) {
      String field = e.getKey().name().toLowerCase(java.util.Locale.ROOT);
      if (e.getKey() == type && e.getValue() == null) {
        errors.add(new FieldDetail(field, "is required: a " + field + " loan renews as " + field));
      } else if (e.getKey() != type && e.getValue() != null) {
        errors.add(new FieldDetail(field, "is not used: this is a " + typeField + " loan"));
      }
    }
    if (!errors.isEmpty()) {
      throw new ValidationFailedException(errors);
    }
  }

  private static void requireRenewableStatus(LoanAccount old) {
    if (old.getStatus() != LoanStatus.ACTIVE && old.getStatus() != LoanStatus.CLOSED) {
      throw new BusinessRuleException(
          "LOAN_NOT_RENEWABLE", "A " + old.getStatus().name() + " loan cannot be renewed");
    }
  }

  private static java.util.Collection<String> acknowledged(RenewalRequest r, LoanType type) {
    java.util.Collection<String> given =
        switch (type) {
          case DAILY -> r.daily().acknowledgedWarnings();
          case WEEKLY -> r.weekly().acknowledgedWarnings();
          case MONTHLY -> r.monthly().acknowledgedWarnings();
        };
    return given == null ? List.of() : given;
  }

  private Customer customerOf(LoanAccount loan) {
    return customers.findById(loan.getCustomerId()).orElseThrow();
  }

  private List<RenewalResponse> responses(List<LoanRenewal> list) {
    if (list.isEmpty()) {
      return List.of();
    }
    Set<Long> loanIds = new HashSet<>();
    for (LoanRenewal r : list) {
      loanIds.add(r.getOldLoanId());
      loanIds.add(r.getNewLoanId());
    }
    Map<Long, LoanAccount> byLoan =
        loans.findByIdIn(loanIds).stream()
            .collect(Collectors.toMap(LoanAccount::getId, Function.identity()));
    Map<Long, Customer> byCustomer =
        customers
            .findAllById(
                byLoan.values().stream()
                    .map(LoanAccount::getCustomerId)
                    .collect(Collectors.toSet()))
            .stream()
            .collect(Collectors.toMap(Customer::getId, Function.identity()));
    Set<Long> paymentIds =
        list.stream()
            .map(LoanRenewal::getSettlementPaymentId)
            .filter(java.util.Objects::nonNull)
            .collect(Collectors.toSet());
    Map<Long, String> receipts = records.receiptNumbers(paymentIds);
    Map<Long, String> names =
        records.userNames(list.stream().map(LoanRenewal::getCreatedBy).collect(Collectors.toSet()));
    Map<Long, BigDecimal> interestByPayment = records.interestPortions(paymentIds);
    return list.stream()
        .map(r -> {
          LoanAccount o = byLoan.get(r.getOldLoanId());
          Customer c = byCustomer.get(o.getCustomerId());
          Long pid = r.getSettlementPaymentId();
          return new RenewalResponse(
              r.getPublicId(),
              r.getMode().name(),
              r.getRenewalDate(),
              o.getLoanNumber(),
              byLoan.get(r.getNewLoanId()).getLoanNumber(),
              o.getLoanType().name(),
              c.getCustomerRef(),
              c.getFullName(),
              r.getOldOutstanding(),
              r.getWaivedAmount(),
              r.getCarriedForwardAmount(),
              r.getNetCashDisbursed(),
              pid == null ? Amounts.ZERO : interestByPayment.get(pid),
              pid == null ? null : receipts.get(pid),
              r.getReason(),
              names.get(r.getCreatedBy()),
              r.getCreatedAt());
        })
        .toList();
  }
}
