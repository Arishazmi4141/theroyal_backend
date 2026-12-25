package com.theroyal.topup.service;

import com.theroyal.accounting.entity.AccountCodes;
import com.theroyal.accounting.entity.JournalType;
import com.theroyal.accounting.service.LedgerPostingService;
import com.theroyal.accounting.service.Posting;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.collection.repository.PaymentRecords;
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
import com.theroyal.loan.calculation.IllegalTermsException;
import com.theroyal.loan.calculation.LoanPosition;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.calculation.PricingModel;
import com.theroyal.loan.calculation.TopupCalculator;
import com.theroyal.loan.entity.Installment;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.entity.LoanStatus;
import com.theroyal.loan.entity.ScheduleVersion;
import com.theroyal.loan.repository.InstallmentWriter;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.repository.ScheduleVersionRepository;
import com.theroyal.loan.service.LoanOrigination;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.loan.service.LoanQueryService.LoanState;
import com.theroyal.loanproduct.entity.LoanProduct;
import com.theroyal.loanproduct.repository.LoanProductRepository;
import com.theroyal.notification.entity.NotificationType;
import com.theroyal.notification.service.NotificationService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.security.Permissions;
import com.theroyal.security.ScopeDeniedException;
import com.theroyal.settings.service.HolidayService;
import com.theroyal.topup.dto.TopupDecisionRequest;
import com.theroyal.topup.dto.TopupPreview;
import com.theroyal.topup.dto.TopupRequest;
import com.theroyal.topup.dto.TopupResponse;
import com.theroyal.topup.dto.TopupResult;
import com.theroyal.topup.dto.TopupTermsRequest;
import com.theroyal.topup.entity.LoanTopup;
import com.theroyal.topup.entity.TopupStatus;
import com.theroyal.topup.repository.LoanTopupRepository;
import java.math.BigDecimal;
import java.math.RoundingMode;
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
import org.springframework.data.domain.Pageable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Top-ups (spec §8, FR TOP-01..03, A-21, Q-9 combined schedule, Q-28 collectors may request).
 * Approval disburses at once, in one transaction: the request is decided, future installments are
 * superseded by a new schedule segment, the loan's totals grow, and a TOPUP_DISBURSEMENT journal
 * posts the cash out. Arrears are never superseded. Monthly loans are renewed, not topped up.
 */
@Service
public class TopupService {

  public static final String APPROVE_ENDPOINT = "POST /api/v1/topups/{id}/approve";

  /** How far ahead the effective date may be set. */
  static final int MAX_EFFECTIVE_DAYS_AHEAD = 366;

  /** Everything decided for the terms of a top-up; shared by preview and approval. */
  private record Plan(
      LoanAccount loan,
      LoanState state,
      LoanPosition before,
      BigDecimal amount,
      BigDecimal interest,
      BigDecimal ratePercent,
      String interestBasis,
      LocalDate effectiveDate,
      TopupCalculator.Segment segment,
      Map<String, String> warnings) {}

  private final LoanTopupRepository topups;
  private final LoanAccountRepository loans;
  private final LoanProductRepository products;
  private final CustomerRepository customers;
  private final ScheduleVersionRepository versions;
  private final InstallmentWriter installmentWriter;
  private final LoanQueryService loanQueries;
  private final LoanCacheRefresher refresher;
  private final LedgerPostingService ledger;
  private final PaymentRecords records;
  private final HolidayService holidays;
  private final IdempotencyService idempotency;
  private final NotificationService notifications;
  private final AuditService audit;
  private final BusinessTime time;

  public TopupService(
      LoanTopupRepository topups,
      LoanAccountRepository loans,
      LoanProductRepository products,
      CustomerRepository customers,
      ScheduleVersionRepository versions,
      InstallmentWriter installmentWriter,
      LoanQueryService loanQueries,
      LoanCacheRefresher refresher,
      LedgerPostingService ledger,
      PaymentRecords records,
      HolidayService holidays,
      IdempotencyService idempotency,
      NotificationService notifications,
      AuditService audit,
      BusinessTime time) {
    this.topups = topups;
    this.loans = loans;
    this.products = products;
    this.customers = customers;
    this.versions = versions;
    this.installmentWriter = installmentWriter;
    this.loanQueries = loanQueries;
    this.refresher = refresher;
    this.ledger = ledger;
    this.records = records;
    this.holidays = holidays;
    this.idempotency = idempotency;
    this.notifications = notifications;
    this.audit = audit;
    this.time = time;
  }

  // ------------------------------------------------------------------ request

  /**
   * An admin, or the collector of an assigned daily loan, asks for a top-up. Other callers get 404
   * (audited). One open request per loan.
   */
  @Transactional(noRollbackFor = ScopeDeniedException.class)
  public TopupResponse request(
      String loanNumber, TopupRequest body, AuthenticatedUser me, ClientInfo client) {
    LoanAccount readable = loanQueries.requireReadable(loanNumber, me, client).loan();
    LoanAccount loan = loans.findByIdForUpdate(readable.getId()).orElseThrow();
    requireToppable(loan);
    if (!topups.findByLoanIdAndStatusIn(loan.getId(), openStatuses()).isEmpty()) {
      throw new ConflictException(
          "TOPUP_ALREADY_REQUESTED", "A top-up of this loan is already waiting for a decision");
    }
    BigDecimal amount = Amounts.positiveMoney(body.amount(), "amount");
    String reason = requireText(body.reason(), "reason");
    LoanTopup t =
        topups.saveAndFlush(new LoanTopup(loan.getId(), amount, reason, me.userId(), time.now()));
    if (!me.has(Permissions.TOPUP_APPROVE)) {
      notifications.notifyAdmins(
          NotificationType.REQUEST,
          "Top-up requested: " + loan.getLoanNumber(),
          Rupees.format(amount) + " — " + reason,
          "/admin/topups/" + t.getPublicId());
    }
    audit.record(
        AuditEntry.of(AuditAction.TOPUP_REQUESTED)
            .actor(me.userId(), me.role())
            .entity("LOAN", loan.getLoanNumber())
            .after(
                Map.of(
                    "topupId", t.getPublicId().toString(),
                    "amount", amount.toPlainString(),
                    "reason", reason))
            .client(client)
            .build());
    return responses(List.of(t)).get(0);
  }

  // ------------------------------------------------------------------ decide

  @Transactional(readOnly = true)
  public TopupPreview preview(UUID id, TopupTermsRequest terms) {
    LoanTopup t = topups.findByPublicId(id).orElseThrow(() -> new NotFoundException("Top-up"));
    requireOpen(t);
    LoanAccount loan = loans.findById(t.getLoanId()).orElseThrow();
    Plan plan = plan(t, loan, terms == null ? TopupTermsRequest.empty() : terms);
    return toPreview(t, plan);
  }

  /** Approve and disburse, exactly once per idempotency key. */
  @Transactional
  public IdempotencyService.Result approve(
      UUID id,
      TopupTermsRequest terms,
      UUID idempotencyKey,
      AuthenticatedUser me,
      ClientInfo client) {
    Long loanId =
        topups.findLoanIdByPublicId(id).orElseThrow(() -> new NotFoundException("Top-up"));
    LoanAccount loan = loans.findByIdForUpdate(loanId).orElseThrow();
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("id", id.toString());
    request.put("terms", terms);
    return idempotency.execute(
        me.userId(),
        idempotencyKey,
        APPROVE_ENDPOINT,
        request,
        () -> doApprove(id, loan, terms, me, client));
  }

  private TopupResult doApprove(
      UUID id, LoanAccount loan, TopupTermsRequest terms, AuthenticatedUser me, ClientInfo client) {
    LoanTopup t = topups.findByPublicIdForUpdate(id).orElseThrow();
    requireOpen(t);
    if (terms.disbursementMethod() == null) {
      throw ValidationFailedException.of("disbursementMethod", "is required");
    }
    Plan plan = plan(t, loan, terms);
    LoanOrigination.requireAcknowledged(plan.warnings(), terms.acknowledgedWarnings());
    LocalDate today = time.today();
    Instant now = time.now();
    TopupCalculator.Segment segment = plan.segment();

    int versionNo =
        versions.findByLoanIdOrderByVersionNoAsc(loan.getId()).stream()
                .mapToInt(ScheduleVersion::getVersionNo)
                .max()
                .orElse(0)
            + 1;
    ScheduleVersion version =
        versions.saveAndFlush(
            ScheduleVersion.topup(
                loan.getId(),
                versionNo,
                t.getId(),
                plan.effectiveDate(),
                segment.installmentAmount(),
                segment.count(),
                segment.segmentTotal(),
                "Top-up of " + Rupees.format(plan.amount()),
                me.userId()));
    Map<Long, Installment> rows =
        plan.state().rows().stream()
            .collect(Collectors.toMap(Installment::getId, Function.identity()));
    for (Long supersededId : segment.supersededIds()) {
      rows.get(supersededId).supersede(version.getId());
    }
    loans.flush();
    installmentWriter.insert(loan.getId(), version.getId(), segment.lines());
    loan.applyTopUp(
        plan.amount(),
        plan.interest(),
        segment.installmentAmount(),
        segment.lastInstallmentAmount(),
        segment.keptCount() + segment.count(),
        segment.expectedEndDate(),
        me.userId());
    String note = Texts.clean(terms.note());
    t.disburse(
        plan.amount(),
        plan.interest(),
        segment.installmentAmount(),
        plan.effectiveDate(),
        terms.disbursementMethod(),
        me.userId(),
        note,
        now);
    topups.flush();

    LedgerPostingService.Posted journal =
        ledger.post(
            Posting.builder(
                    JournalType.TOPUP_DISBURSEMENT, today, "Top-up of " + loan.getLoanNumber())
                .loan(loan.getId())
                .topup(t.getId())
                .actor(me.userId())
                .debit(AccountCodes.LOANS_RECEIVABLE, loan.getId(), plan.amount())
                .credit(
                    LoanOrigination.cashAccount(terms.disbursementMethod()), null, plan.amount())
                .build());
    refresher.refresh(loan, new HashSet<>(segment.supersededIds()), today);

    if (t.getRequestedBy() != me.userId()) {
      notifications.notifyUser(
          t.getRequestedBy(),
          NotificationType.REQUEST,
          "Top-up approved: " + loan.getLoanNumber(),
          Rupees.format(plan.amount()) + " disbursed" + (note == null ? "" : ". " + note),
          "/employee/requests");
    }
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("topupId", t.getPublicId().toString());
    details.put("requestedAmount", t.getRequestedAmount().toPlainString());
    details.put("amount", plan.amount().toPlainString());
    details.put("interestAmount", plan.interest().toPlainString());
    details.put("interestBasis", plan.interestBasis());
    details.put("installmentAmount", segment.installmentAmount().toPlainString());
    details.put("lastInstallmentAmount", segment.lastInstallmentAmount().toPlainString());
    details.put("effectiveDate", plan.effectiveDate().toString());
    details.put("futureUnpaid", segment.futureUnpaid().toPlainString());
    details.put("supersededInstallments", segment.supersededIds().size());
    details.put("segmentTotal", segment.segmentTotal().toPlainString());
    details.put("segmentInstallments", segment.count());
    details.put("newExpectedEndDate", segment.expectedEndDate().toString());
    details.put("scheduleVersion", versionNo);
    details.put("disbursementMethod", terms.disbursementMethod().name());
    details.put("journalNo", journal.journalNo());
    details.put("acknowledgedWarnings", List.copyOf(plan.warnings().keySet()));
    audit.record(
        AuditEntry.of(AuditAction.TOPUP_DISBURSED)
            .actor(me.userId(), me.role())
            .entity("LOAN", loan.getLoanNumber())
            .after(details)
            .client(client)
            .build());
    return new TopupResult(
        responses(List.of(t)).get(0), loanQueries.adminView(loan), journal.journalNo());
  }

  @Transactional
  public TopupResponse reject(
      UUID id, TopupDecisionRequest body, AuthenticatedUser me, ClientInfo client) {
    LoanTopup t =
        topups.findByPublicIdForUpdate(id).orElseThrow(() -> new NotFoundException("Top-up"));
    requireOpen(t);
    String note = requireText(body == null ? null : body.note(), "note");
    t.reject(me.userId(), note, time.now());
    topups.flush();
    String loanNumber = loanQueries.loanNumbers(List.of(t.getLoanId())).get(t.getLoanId());
    if (t.getRequestedBy() != me.userId()) {
      notifications.notifyUser(
          t.getRequestedBy(),
          NotificationType.REQUEST,
          "Top-up rejected: " + loanNumber,
          note,
          "/employee/requests");
    }
    audit.record(
        AuditEntry.of(AuditAction.TOPUP_REJECTED)
            .actor(me.userId(), me.role())
            .entity("LOAN", loanNumber)
            .after(Map.of("topupId", t.getPublicId().toString(), "note", note))
            .client(client)
            .build());
    return responses(List.of(t)).get(0);
  }

  /**
   * Closes the open top-up request of a loan that stops being active (renewal). Called inside the
   * caller's transaction.
   */
  @Transactional(propagation = org.springframework.transaction.annotation.Propagation.MANDATORY)
  public void cancelOpen(LoanAccount loan, String note, AuthenticatedUser me) {
    for (LoanTopup t : topups.findByLoanIdAndStatusIn(loan.getId(), openStatuses())) {
      t.cancel(me.userId(), note, time.now());
      if (t.getRequestedBy() != me.userId()) {
        notifications.notifyUser(
            t.getRequestedBy(),
            NotificationType.REQUEST,
            "Top-up cancelled: " + loan.getLoanNumber(),
            note,
            "/employee/requests");
      }
    }
    topups.flush();
  }

  // ------------------------------------------------------------------ reads

  @Transactional(readOnly = true)
  public Page<TopupResponse> list(
      TopupStatus status, String loanNumber, UUID customerId, Pageable pageable) {
    Long customer = null;
    if (customerId != null) {
      customer = customers.findByPublicId(customerId).map(c -> c.getId()).orElse(null);
      if (customer == null) {
        return Page.empty(pageable);
      }
    }
    Long loanId = null;
    if (loanNumber != null && !loanNumber.isBlank()) {
      loanId = loanQueries.loanId(loanNumber.strip());
      if (loanId == null) {
        return Page.empty(pageable);
      }
    }
    Page<LoanTopup> page = topups.search(status, loanId, customer, pageable);
    List<TopupResponse> items = responses(page.getContent());
    return new org.springframework.data.domain.PageImpl<>(items, pageable, page.getTotalElements());
  }

  @Transactional(readOnly = true)
  public TopupResponse get(UUID id) {
    return responses(
            List.of(topups.findByPublicId(id).orElseThrow(() -> new NotFoundException("Top-up"))))
        .get(0);
  }

  /** The caller's own requests (E-15). */
  @Transactional(readOnly = true)
  public List<TopupResponse> mine(AuthenticatedUser me) {
    return responses(topups.findByRequestedByOrderByRequestedAtDesc(me.userId()));
  }

  // ------------------------------------------------------------------ planning

  private Plan plan(LoanTopup t, LoanAccount loan, TopupTermsRequest terms) {
    requireToppable(loan);
    LocalDate today = time.today();
    List<FieldDetail> errors = new ArrayList<>();
    LocalDate e = terms.effectiveDate() != null ? terms.effectiveDate() : today;
    if (e.isBefore(today)) {
      errors.add(new FieldDetail("effectiveDate", "cannot be in the past"));
    } else if (e.isAfter(today.plusDays(MAX_EFFECTIVE_DAYS_AHEAD))) {
      errors.add(new FieldDetail("effectiveDate", "is too far ahead"));
    }
    if (!errors.isEmpty()) {
      throw new ValidationFailedException(errors);
    }
    BigDecimal amount = terms.amount() != null ? terms.amount() : t.getRequestedAmount();
    LoanProduct product =
        loan.getProductId() == null ? null : products.findById(loan.getProductId()).orElse(null);
    BigDecimal rate;
    String basis;
    if (product != null
        && product.getPricingModel() == PricingModel.FLAT_TOTAL
        && product.getDefaultRatePercent() != null) {
      rate = product.getDefaultRatePercent();
      basis = "PRODUCT_RATE";
    } else {
      rate = Amounts.interestPercent(loan.getContractInterestTotal(), loan.totalPrincipal());
      basis = "LOAN_RATE";
    }
    BigDecimal interest =
        terms.interestAmount() != null
            ? terms.interestAmount()
            : amount.multiply(rate).divide(Amounts.HUNDRED, 2, RoundingMode.HALF_UP);
    BigDecimal installment =
        terms.installmentAmount() != null ? terms.installmentAmount() : loan.getInstallmentAmount();

    LoanState state = loanQueries.state(loan);
    TopupCalculator.Segment segment;
    try {
      segment =
          TopupCalculator.calculate(
              state.snapshots(),
              new TopupCalculator.Terms(amount, interest, installment, e),
              new TopupCalculator.Calendar(
                  loan.getLoanType(),
                  loan.getFirstDueDate(),
                  loan.getLoanType() == LoanType.DAILY ? loan.collectionDaySet() : null,
                  holidays.datesFrom(e)));
    } catch (IllegalTermsException ex) {
      throw ValidationFailedException.of(ex.field(), ex.getMessage());
    }
    BigDecimal newInterest = loan.getContractInterestTotal().add(interest);
    BigDecimal newPrincipal = loan.totalPrincipal().add(amount);
    if (product != null && product.getMaxInterestPercent() != null) {
      BigDecimal percent = Amounts.interestPercent(newInterest, newPrincipal);
      if (percent.compareTo(product.getMaxInterestPercent()) > 0) {
        throw ValidationFailedException.of(
            "interestAmount",
            "gives "
                + percent.stripTrailingZeros().toPlainString()
                + "% interest on the loan, above the product cap of "
                + product.getMaxInterestPercent().stripTrailingZeros().toPlainString()
                + "%");
      }
    }
    LoanPosition before = loanQueries.position(state, today);
    Map<String, String> warnings = new LinkedHashMap<>();
    if (interest.signum() == 0) {
      warnings.put("ZERO_INTEREST", "The top-up adds no interest: it earns nothing.");
    }
    if (!Amounts.isWholeRupee(segment.installmentAmount())
        || !Amounts.isWholeRupee(segment.lastInstallmentAmount())) {
      warnings.put(
          "INSTALLMENT_HAS_PAISE",
          "The new installments ("
              + Rupees.format(segment.installmentAmount())
              + ", last "
              + Rupees.format(segment.lastInstallmentAmount())
              + ") have paise.");
    }
    if (before.arrears().signum() > 0) {
      warnings.put(
          "LOAN_HAS_ARREARS",
          "Arrears of "
              + Rupees.format(before.arrears())
              + " stay owed and are collected before the new installments.");
    }
    return new Plan(loan, state, before, amount, interest, rate, basis, e, segment, warnings);
  }

  private TopupPreview toPreview(LoanTopup t, Plan plan) {
    LoanAccount loan = plan.loan();
    TopupCalculator.Segment s = plan.segment();
    BigDecimal principalAfter = loan.totalPrincipal().add(plan.amount());
    BigDecimal interestAfter = loan.getContractInterestTotal().add(plan.interest());
    BigDecimal outstandingAfter =
        plan.before().totalOutstanding().add(plan.amount()).add(plan.interest());
    List<TopupPreview.Line> lines = new ArrayList<>();
    for (int i = 0; i < s.lines().size(); i++) {
      if (i < 10 || i >= s.lines().size() - 3) {
        var l = s.lines().get(i);
        lines.add(new TopupPreview.Line(l.seq(), l.dueDate(), l.amount()));
      }
    }
    return new TopupPreview(
        responses(List.of(t)).get(0),
        new TopupPreview.Loan(
            loan.getLoanNumber(),
            loan.getLoanType().name(),
            loan.totalPrincipal(),
            loan.getTotalPayable(),
            plan.before().totalOutstanding(),
            loan.getInstallmentAmount(),
            loan.getExpectedEndDate()),
        plan.amount().setScale(2),
        plan.interest().setScale(2),
        plan.ratePercent(),
        plan.interestBasis(),
        s.installmentAmount(),
        s.lastInstallmentAmount(),
        plan.effectiveDate(),
        s.futureUnpaid(),
        s.supersededIds().size(),
        s.segmentTotal(),
        s.count(),
        s.firstDueDate(),
        s.expectedEndDate(),
        plan.before().arrears(),
        new TopupPreview.After(
            principalAfter,
            interestAfter,
            principalAfter.add(interestAfter),
            outstandingAfter,
            plan.before().principalOutstanding().add(plan.amount()),
            s.keptCount() + s.count()),
        plan.warnings().entrySet().stream()
            .map(w -> new TopupPreview.Warning(w.getKey(), w.getValue()))
            .toList(),
        lines);
  }

  // ------------------------------------------------------------------ helpers

  private static void requireToppable(LoanAccount loan) {
    if (loan.getStatus() != LoanStatus.ACTIVE) {
      throw new BusinessRuleException(
          "LOAN_NOT_ACTIVE",
          "This loan is " + loan.getStatus().name() + " and cannot be topped up");
    }
    if (loan.getLoanType() == LoanType.MONTHLY) {
      throw new BusinessRuleException(
          "TOPUP_NOT_SUPPORTED", "Monthly loans are renewed, not topped up");
    }
  }

  private static void requireOpen(LoanTopup t) {
    if (!t.getStatus().isOpen()) {
      throw new ConflictException(
          "TOPUP_ALREADY_DECIDED", "This top-up was already " + t.getStatus().name());
    }
  }

  private static Set<TopupStatus> openStatuses() {
    return Set.of(TopupStatus.REQUESTED, TopupStatus.APPROVED);
  }

  private static String requireText(String value, String field) {
    String cleaned = Texts.clean(value);
    if (cleaned == null || cleaned.length() < 5) {
      throw ValidationFailedException.of(field, "must be at least 5 characters");
    }
    return cleaned;
  }

  private List<TopupResponse> responses(List<LoanTopup> list) {
    if (list.isEmpty()) {
      return List.of();
    }
    Map<Long, LoanAccount> byLoan =
        loans
            .findByIdIn(list.stream().map(LoanTopup::getLoanId).collect(Collectors.toSet()))
            .stream()
            .collect(Collectors.toMap(LoanAccount::getId, Function.identity()));
    Map<Long, Customer> byCustomer =
        customers
            .findAllById(
                byLoan.values().stream()
                    .map(LoanAccount::getCustomerId)
                    .collect(Collectors.toSet()))
            .stream()
            .collect(Collectors.toMap(Customer::getId, Function.identity()));
    Set<Long> userIds = new HashSet<>();
    for (LoanTopup t : list) {
      userIds.add(t.getRequestedBy());
      if (t.getDecidedBy() != null) {
        userIds.add(t.getDecidedBy());
      }
    }
    Map<Long, String> names = records.userNames(userIds);
    return list.stream()
        .map(t -> {
          LoanAccount l = byLoan.get(t.getLoanId());
          Customer c = byCustomer.get(l.getCustomerId());
          return new TopupResponse(
              t.getPublicId(),
              t.getStatus().name(),
              l.getLoanNumber(),
              l.getLoanType().name(),
              c.getCustomerRef(),
              c.getFullName(),
              t.getRequestedAmount(),
              t.getReason(),
              t.getRequestedAt(),
              names.get(t.getRequestedBy()),
              t.getAmount(),
              t.getInterestAmount(),
              t.getNewInstallmentAmount(),
              t.getEffectiveDate(),
              t.getDisbursementMethod() == null ? null : t.getDisbursementMethod().name(),
              t.getDecidedAt(),
              t.getDecidedBy() == null ? null : names.get(t.getDecidedBy()),
              t.getDecisionNote());
        })
        .toList();
  }
}
