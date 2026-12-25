package com.theroyal.loan.reschedule;

import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.collection.repository.PaymentRecords;
import com.theroyal.collection.service.LoanCacheRefresher;
import com.theroyal.common.api.ApiErrorResponse.FieldDetail;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.common.money.Rupees;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.loan.calculation.Amounts;
import com.theroyal.loan.calculation.IllegalTermsException;
import com.theroyal.loan.calculation.LoanPosition;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.calculation.RescheduleCalculator;
import com.theroyal.loan.calculation.TopupCalculator;
import com.theroyal.loan.entity.Installment;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.entity.LoanStatus;
import com.theroyal.loan.entity.ScheduleVersion;
import com.theroyal.loan.repository.InstallmentWriter;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.repository.ScheduleVersionRepository;
import com.theroyal.loan.service.LoanOrigination;
import com.theroyal.loan.service.LoanPermissions;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.loan.service.LoanQueryService.LoanState;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.settings.service.HolidayService;
import java.math.BigDecimal;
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
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reschedule / extension (spec §9, DL-07, WL-03): an admin replaces the installments due after an
 * effective date (and, optionally, the arrears) with a new segment of regular installments, for
 * example a lower daily amount over a longer period. What the loan owes never changes; the old
 * installments stay as superseded history. Daily and weekly loans only (monthly loans are renewed
 * or settled).
 */
@Service
public class RescheduleService {

  public static final String RESCHEDULE_ENDPOINT = "POST /api/v1/loans/{loanNumber}/reschedule";

  /** How far ahead the effective date may be set (as for top-ups). */
  static final int MAX_EFFECTIVE_DAYS_AHEAD = 366;

  private record Plan(
      LoanAccount loan,
      LoanState state,
      LoanPosition before,
      LocalDate effectiveDate,
      boolean fold,
      TopupCalculator.Segment segment,
      Map<String, String> warnings) {}

  private final LoanAccountRepository loans;
  private final ScheduleVersionRepository versions;
  private final InstallmentWriter installmentWriter;
  private final LoanQueryService loanQueries;
  private final LoanCacheRefresher refresher;
  private final PaymentRecords records;
  private final HolidayService holidays;
  private final IdempotencyService idempotency;
  private final AuditService audit;
  private final BusinessTime time;

  public RescheduleService(
      LoanAccountRepository loans,
      ScheduleVersionRepository versions,
      InstallmentWriter installmentWriter,
      LoanQueryService loanQueries,
      LoanCacheRefresher refresher,
      PaymentRecords records,
      HolidayService holidays,
      IdempotencyService idempotency,
      AuditService audit,
      BusinessTime time) {
    this.loans = loans;
    this.versions = versions;
    this.installmentWriter = installmentWriter;
    this.loanQueries = loanQueries;
    this.refresher = refresher;
    this.records = records;
    this.holidays = holidays;
    this.idempotency = idempotency;
    this.audit = audit;
    this.time = time;
  }

  @Transactional(readOnly = true)
  public ReschedulePreview preview(String loanNumber, RescheduleRequest r, AuthenticatedUser me) {
    LoanAccount loan =
        loans.findByLoanNumber(loanNumber).orElseThrow(() -> new NotFoundException("Loan"));
    LoanPermissions.requireManage(loan, me);
    return toPreview(plan(loan, r == null ? RescheduleRequest.empty() : r));
  }

  /** Reschedules exactly once per idempotency key. */
  @Transactional
  public IdempotencyService.Result reschedule(
      String loanNumber,
      RescheduleRequest r,
      UUID idempotencyKey,
      AuthenticatedUser me,
      ClientInfo client) {
    LoanAccount loan =
        loans
            .findByLoanNumberForUpdate(loanNumber)
            .orElseThrow(() -> new NotFoundException("Loan"));
    LoanPermissions.requireManage(loan, me);
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("loanNumber", loanNumber);
    request.put("body", r);
    return idempotency.execute(
        me.userId(),
        idempotencyKey,
        RESCHEDULE_ENDPOINT,
        request,
        () -> doReschedule(loan, r, me, client));
  }

  private RescheduleResult doReschedule(
      LoanAccount loan, RescheduleRequest r, AuthenticatedUser me, ClientInfo client) {
    String reason = Texts.clean(r.reason());
    if (reason == null || reason.length() < 5) {
      throw ValidationFailedException.of("reason", "must be at least 5 characters");
    }
    Plan plan = plan(loan, r);
    if (records.hasPendingReversalRequest(loan.getId())) {
      throw new BusinessRuleException(
          "PENDING_REVERSAL_REQUEST",
          "Decide the pending reversal request on this loan before rescheduling it");
    }
    LoanOrigination.requireAcknowledged(plan.warnings(), r.acknowledgedWarnings());
    TopupCalculator.Segment s = plan.segment();
    ReschedulePreview terms = toPreview(plan);

    int versionNo = nextVersionNo(loan);
    ScheduleVersion version =
        versions.saveAndFlush(
            new ScheduleVersion(
                loan.getId(),
                versionNo,
                ScheduleVersion.Reason.RESCHEDULE,
                plan.effectiveDate(),
                s.installmentAmount(),
                s.count(),
                s.segmentTotal(),
                reason,
                me.userId()));
    Map<Long, Installment> rows =
        plan.state().rows().stream()
            .collect(Collectors.toMap(Installment::getId, Function.identity()));
    for (Long id : s.supersededIds()) {
      rows.get(id).supersede(version.getId());
    }
    loans.flush();
    installmentWriter.insert(loan.getId(), version.getId(), s.lines());
    loan.reschedule(
        s.installmentAmount(),
        s.lastInstallmentAmount(),
        s.keptCount() + s.count(),
        s.expectedEndDate(),
        me.userId());
    refresher.refresh(loan, new HashSet<>(s.supersededIds()), time.today());

    Map<String, Object> before = new LinkedHashMap<>();
    before.put("installmentAmount", terms.currentInstallmentAmount().toPlainString());
    before.put("expectedEndDate", terms.currentExpectedEndDate().toString());
    before.put("arrears", terms.arrears().toPlainString());
    Map<String, Object> after = new LinkedHashMap<>();
    after.put("scheduleVersion", versionNo);
    after.put("reason", reason);
    after.put("effectiveDate", plan.effectiveDate().toString());
    after.put("foldArrears", plan.fold());
    after.put("futureUnpaid", s.futureUnpaid().toPlainString());
    after.put("foldedInstallments", s.foldedCount());
    after.put("foldedUnpaid", s.foldedUnpaid().toPlainString());
    after.put("supersededInstallments", s.supersededIds().size());
    after.put("segmentTotal", s.segmentTotal().toPlainString());
    after.put("installmentAmount", s.installmentAmount().toPlainString());
    after.put("lastInstallmentAmount", s.lastInstallmentAmount().toPlainString());
    after.put("segmentInstallments", s.count());
    after.put("expectedEndDate", s.expectedEndDate().toString());
    after.put("acknowledgedWarnings", List.copyOf(plan.warnings().keySet()));
    audit.record(
        AuditEntry.of(AuditAction.LOAN_RESCHEDULED)
            .actor(me.userId(), me.role())
            .entity("LOAN", loan.getLoanNumber())
            .before(before)
            .after(after)
            .client(client)
            .build());
    return new RescheduleResult(versionNo, terms, loanQueries.adminView(loan));
  }

  int nextVersionNo(LoanAccount loan) {
    return versions.findByLoanIdOrderByVersionNoAsc(loan.getId()).stream()
            .mapToInt(ScheduleVersion::getVersionNo)
            .max()
            .orElse(0)
        + 1;
  }

  // ------------------------------------------------------------------ planning

  private Plan plan(LoanAccount loan, RescheduleRequest r) {
    if (loan.getStatus() != LoanStatus.ACTIVE) {
      throw new BusinessRuleException(
          "LOAN_NOT_ACTIVE",
          "This loan is " + loan.getStatus().name() + " and cannot be rescheduled");
    }
    if (loan.getLoanType() == LoanType.MONTHLY) {
      throw new BusinessRuleException(
          "RESCHEDULE_NOT_SUPPORTED", "Monthly loans are renewed or settled, not rescheduled");
    }
    LocalDate today = time.today();
    LocalDate e = r.effectiveDate() != null ? r.effectiveDate() : today;
    List<FieldDetail> errors = new ArrayList<>();
    if (e.isBefore(today)) {
      errors.add(new FieldDetail("effectiveDate", "cannot be in the past"));
    } else if (e.isAfter(today.plusDays(MAX_EFFECTIVE_DAYS_AHEAD))) {
      errors.add(new FieldDetail("effectiveDate", "is too far ahead"));
    }
    if (!errors.isEmpty()) {
      throw new ValidationFailedException(errors);
    }
    BigDecimal installment =
        r.installmentAmount() != null ? r.installmentAmount() : loan.getInstallmentAmount();
    LoanState state = loanQueries.state(loan);
    TopupCalculator.Segment segment;
    try {
      segment =
          RescheduleCalculator.calculate(
              state.snapshots(),
              installment,
              e,
              today,
              r.fold(),
              new TopupCalculator.Calendar(
                  loan.getLoanType(),
                  loan.getFirstDueDate(),
                  loan.getLoanType() == LoanType.DAILY ? loan.collectionDaySet() : null,
                  holidays.datesFrom(e)));
    } catch (IllegalTermsException ex) {
      if (TopupCalculator.NOTHING_TO_RESCHEDULE.equals(ex.code())) {
        throw new BusinessRuleException(
            TopupCalculator.NOTHING_TO_RESCHEDULE,
            "Nothing is left to pay on the installments this reschedule would replace");
      }
      throw ValidationFailedException.of(ex.field(), ex.getMessage());
    }
    LoanPosition before = loanQueries.position(state, today);
    return new Plan(
        loan, state, before, e, r.fold(), segment, warnings(state, before, segment, r.fold()));
  }

  static Map<String, String> warnings(
      LoanState state, LoanPosition before, TopupCalculator.Segment s, boolean fold) {
    Map<String, String> warnings = new LinkedHashMap<>();
    if (!Amounts.isWholeRupee(s.installmentAmount())
        || !Amounts.isWholeRupee(s.lastInstallmentAmount())) {
      warnings.put(
          "INSTALLMENT_HAS_PAISE",
          "The new installments ("
              + Rupees.format(s.installmentAmount())
              + ", last "
              + Rupees.format(s.lastInstallmentAmount())
              + ") have paise.");
    }
    if (!fold && before.arrears().signum() > 0) {
      warnings.put(
          "LOAN_HAS_ARREARS",
          "Arrears of "
              + Rupees.format(before.arrears())
              + " stay owed and are collected before the new installments.");
    }
    Set<Long> replaced = new HashSet<>(s.supersededIds());
    long partPaid =
        state.snapshots().stream()
            .filter(i -> replaced.contains(i.id()) && i.allocated().signum() > 0)
            .count();
    if (partPaid > 0) {
      warnings.put(
          "PAID_INSTALLMENTS_REPLACED",
          partPaid
              + " installment(s) being replaced already received money: the receipts paid"
              + " towards them can no longer be reversed afterwards.");
    }
    return warnings;
  }

  private ReschedulePreview toPreview(Plan plan) {
    LoanAccount loan = plan.loan();
    TopupCalculator.Segment s = plan.segment();
    List<ReschedulePreview.Line> lines = new ArrayList<>();
    for (int i = 0; i < s.lines().size(); i++) {
      if (i < 10 || i >= s.lines().size() - 3) {
        var l = s.lines().get(i);
        lines.add(new ReschedulePreview.Line(l.seq(), l.dueDate(), l.amount()));
      }
    }
    return new ReschedulePreview(
        loan.getLoanNumber(),
        loan.getLoanType().name(),
        plan.effectiveDate(),
        plan.fold(),
        plan.before().totalOutstanding(),
        plan.before().arrears(),
        loan.getInstallmentAmount(),
        loan.getExpectedEndDate(),
        s.futureUnpaid(),
        s.foldedCount(),
        s.foldedUnpaid(),
        s.supersededIds().size(),
        s.segmentTotal(),
        s.installmentAmount(),
        s.lastInstallmentAmount(),
        s.count(),
        s.firstDueDate(),
        s.expectedEndDate(),
        s.keptCount() + s.count(),
        plan.warnings().entrySet().stream()
            .map(w -> new ReschedulePreview.Warning(w.getKey(), w.getValue()))
            .toList(),
        lines);
  }
}
