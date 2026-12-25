package com.theroyal.loan.service;

import com.theroyal.assignment.entity.Assignment;
import com.theroyal.assignment.repository.AssignmentRepository;
import com.theroyal.assignment.service.AssignmentService;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.customer.dto.CustomerBrief;
import com.theroyal.customer.entity.Customer;
import com.theroyal.customer.repository.CustomerRepository;
import com.theroyal.employee.dto.EmployeeBrief;
import com.theroyal.employee.entity.Employee;
import com.theroyal.loan.calculation.Amounts;
import com.theroyal.loan.calculation.CalendarBuilder;
import com.theroyal.loan.calculation.CalendarRow;
import com.theroyal.loan.calculation.CollectionCalendar;
import com.theroyal.loan.calculation.InstallmentSnapshot;
import com.theroyal.loan.calculation.InstallmentStatusRules;
import com.theroyal.loan.calculation.LoanPosition;
import com.theroyal.loan.calculation.LoanPositionCalculator;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.dto.CalendarResponse;
import com.theroyal.loan.dto.CollectorLoanResponse;
import com.theroyal.loan.dto.InstallmentResponse;
import com.theroyal.loan.dto.LoanBalances;
import com.theroyal.loan.dto.LoanListItem;
import com.theroyal.loan.dto.LoanResponse;
import com.theroyal.loan.entity.Installment;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.entity.LoanStatus;
import com.theroyal.loan.entity.ScheduleVersion;
import com.theroyal.loan.repository.InstallmentRepository;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.repository.LoanActivityRepository;
import com.theroyal.loan.repository.ScheduleVersionRepository;
import com.theroyal.loanproduct.repository.LoanProductRepository;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.security.Permissions;
import com.theroyal.security.ScopeDeniedException;
import com.theroyal.security.ScopeGuard;
import com.theroyal.settings.service.HolidayService;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Read side of loans for every loan type: access rules, live balances, schedule and calendar.
 * Balances are recomputed for today on every read, so they never depend on the nightly job.
 */
@Service
public class LoanQueryService {

  public static final Map<String, String> SORT_FIELDS =
      Map.of(
          "loanNumber", "loanNumber",
          "disbursementDate", "disbursementDate",
          "expectedEndDate", "expectedEndDate",
          "totalOutstanding", "totalOutstanding",
          "createdAt", "createdAt");

  /** List filters (all optional); ids are public ids. */
  public record Filter(
      LoanType type, LoanStatus status, UUID customerId, UUID employeeId, String q) {}

  /** A loan the caller may read, and whether it is the full (admin) view. */
  public record Access(LoanAccount loan, boolean full) {}

  /**
   * Everything the calculators need about one loan: installments (entities and snapshots with the
   * money paid towards them), its collection calendar and the money received per day.
   */
  public record LoanState(
      LoanAccount loan,
      List<Installment> rows,
      List<InstallmentSnapshot> snapshots,
      CollectionCalendar calendar,
      Map<LocalDate, BigDecimal> receivedByDay) {}

  private final LoanAccountRepository loans;
  private final InstallmentRepository installments;
  private final LoanActivityRepository activity;
  private final ScheduleVersionRepository versions;
  private final CustomerRepository customers;
  private final LoanProductRepository products;
  private final AssignmentService assignmentService;
  private final AssignmentRepository assignments;
  private final ScopeGuard scope;
  private final HolidayService holidays;
  private final AuditService audit;
  private final BusinessTime time;

  public LoanQueryService(
      LoanAccountRepository loans,
      InstallmentRepository installments,
      LoanActivityRepository activity,
      ScheduleVersionRepository versions,
      CustomerRepository customers,
      LoanProductRepository products,
      AssignmentService assignmentService,
      AssignmentRepository assignments,
      ScopeGuard scope,
      HolidayService holidays,
      AuditService audit,
      BusinessTime time) {
    this.loans = loans;
    this.installments = installments;
    this.activity = activity;
    this.versions = versions;
    this.customers = customers;
    this.products = products;
    this.assignmentService = assignmentService;
    this.assignments = assignments;
    this.scope = scope;
    this.holidays = holidays;
    this.audit = audit;
    this.time = time;
  }

  // ------------------------------------------------------------------ one loan

  /**
   * Admin: {@link LoanResponse}; collector (assigned daily loan): {@link CollectorLoanResponse}.
   */
  @Transactional(noRollbackFor = ScopeDeniedException.class)
  public Object detail(String loanNumber, AuthenticatedUser me, ClientInfo client) {
    Access access = requireReadable(loanNumber, me, client);
    return access.full() ? adminView(access.loan()) : collectorView(access.loan());
  }

  @Transactional(noRollbackFor = ScopeDeniedException.class)
  public List<InstallmentResponse> installments(
      String loanNumber, boolean includeSuperseded, AuthenticatedUser me, ClientInfo client) {
    LoanAccount loan = requireReadable(loanNumber, me, client).loan();
    LocalDate today = time.today();
    LoanState st = state(loan);
    Map<Long, BigDecimal> waived =
        st.rows().stream()
            .collect(Collectors.toMap(Installment::getId, Installment::getWaivedAmount));
    return st.snapshots().stream()
        .filter(s -> includeSuperseded || !s.superseded())
        .map(s -> {
          InstallmentStatusRules.Evaluation e =
              InstallmentStatusRules.evaluate(s, today, loan.getGraceDays());
          BigDecimal w = waived.get(s.id());
          return new InstallmentResponse(
              s.seq(),
              s.versionNo(),
              s.dueDate(),
              s.expected().add(w),
              w,
              s.allocated(),
              s.remaining(),
              e.status().name(),
              e.advance(),
              e.clearedOn(),
              s.adjustmentReason());
        })
        .toList();
  }

  @Transactional(noRollbackFor = ScopeDeniedException.class)
  public CalendarResponse calendar(
      String loanNumber,
      LocalDate from,
      LocalDate to,
      boolean includeSuperseded,
      AuthenticatedUser me,
      ClientInfo client) {
    if (from != null && to != null && to.isBefore(from)) {
      throw ValidationFailedException.of("to", "must not be before 'from'");
    }
    LoanAccount loan = requireReadable(loanNumber, me, client).loan();
    LocalDate today = time.today();
    LoanState state = state(loan);
    LoanPosition p = position(state, today);
    LocalDate start = from != null ? from : loan.getFirstDueDate();
    LocalDate end =
        to != null ? to : latest(loan.getExpectedEndDate(), p.projectedCompletionDate(), today);
    List<CalendarRow> rows =
        CalendarBuilder.build(
            new CalendarBuilder.Input(
                state.snapshots(),
                state.receivedByDay(),
                state.calendar(),
                loan.getTotalPayable(),
                loan.getInterestWaived().add(loan.getPrincipalWrittenOff()),
                loan.getInstallmentAmount(),
                loan.getFirstDueDate(),
                loan.getExpectedEndDate(),
                p.projectedCompletionDate(),
                loan.getGraceDays(),
                includeSuperseded),
            today,
            start,
            end);
    return new CalendarResponse(
        loan.getLoanNumber(),
        loan.getInstallmentAmount(),
        loan.getFirstDueDate(),
        loan.getExpectedEndDate(),
        balances(loan, p),
        start,
        end,
        rows.stream()
            .map(r ->
                new CalendarResponse.Row(
                    r.date(),
                    r.kind().name(),
                    r.seq(),
                    r.expected(),
                    r.receivedThatDay(),
                    r.status() == null ? null : r.status().name(),
                    r.advance(),
                    r.clearedOn(),
                    r.remaining(),
                    r.runningOutstanding()))
            .toList());
  }

  // ------------------------------------------------------------------ lists

  @Transactional(readOnly = true)
  public Page<LoanListItem> list(Filter f, Pageable pageable, AuthenticatedUser me) {
    Set<LoanType> allowed = viewAllTypes(me);
    if (allowed.isEmpty() || (f.type() != null && !allowed.contains(f.type()))) {
      return Page.empty(pageable);
    }
    Specification<LoanAccount> spec =
        (root, query, cb) -> root.get("loanType").in(f.type() != null ? Set.of(f.type()) : allowed);
    if (f.status() != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("status"), f.status()));
    }
    if (f.customerId() != null) {
      Long customerId = customers.findByPublicId(f.customerId()).map(Customer::getId).orElse(-1L);
      spec = spec.and((root, query, cb) -> cb.equal(root.get("customerId"), customerId));
    }
    if (f.employeeId() != null) {
      spec = spec.and(customerCurrentlyAssignedTo(f.employeeId(), null));
    }
    String q = Texts.clean(f.q());
    if (q != null) {
      String like = Texts.likeContains(q.toLowerCase(Locale.ROOT));
      spec =
          spec.and((root, query, cb) -> {
            Subquery<Long> sub = query.subquery(Long.class);
            Root<Customer> c = sub.from(Customer.class);
            sub.select(c.get("id"))
                .where(
                    cb.or(
                        cb.like(cb.lower(c.get("fullName")), like, '\\'),
                        cb.like(cb.lower(c.get("customerRef")), like, '\\')));
            return cb.or(
                cb.like(cb.lower(root.get("loanNumber")), like, '\\'),
                root.get("customerId").in(sub));
          });
    }
    return toListItems(loans.findAll(spec, pageable));
  }

  /** The collector's assigned daily loans (E-04); default status ACTIVE. */
  @Transactional(readOnly = true)
  public Page<CollectorLoanResponse> myLoans(
      AuthenticatedUser me, LoanStatus status, Pageable pageable) {
    Long employeeId = scope.employeeIdOf(me).orElse(null);
    if (employeeId == null) {
      return Page.empty(pageable);
    }
    LoanStatus s = status == null ? LoanStatus.ACTIVE : status;
    Specification<LoanAccount> spec =
        (root, query, cb) ->
            cb.and(cb.equal(root.get("loanType"), LoanType.DAILY), cb.equal(root.get("status"), s));
    spec = spec.and(customerCurrentlyAssignedTo(null, employeeId));
    Page<LoanAccount> page = loans.findAll(spec, pageable);
    Map<Long, LoanState> states = states(page.getContent());
    Map<Long, Customer> byId = customersOf(page.getContent());
    return page.map(l -> collectorView(states.get(l.getId()), byId.get(l.getCustomerId())));
  }

  /** ACTIVE daily loans of customers currently assigned to the employee (E-05, E-07). */
  @Transactional(readOnly = true)
  public List<LoanAccount> assignedActiveDailyLoans(long employeeId) {
    Specification<LoanAccount> spec =
        (root, query, cb) ->
            cb.and(
                cb.equal(root.get("loanType"), LoanType.DAILY),
                cb.equal(root.get("status"), LoanStatus.ACTIVE));
    return loans.findAll(spec.and(customerCurrentlyAssignedTo(null, employeeId)));
  }

  // ------------------------------------------------------------------ shared helpers

  /** The live position of a loan for {@code asOf}. */
  @Transactional(readOnly = true)
  public LoanPosition position(LoanAccount loan, LocalDate asOf) {
    return position(state(loan), asOf);
  }

  /** The state of one loan, read now (after any writes of the current transaction). */
  @Transactional(readOnly = true)
  public LoanState state(LoanAccount loan) {
    return states(List.of(loan)).get(loan.getId());
  }

  /** States of several loans with a fixed number of queries. */
  @Transactional(readOnly = true)
  public Map<Long, LoanState> states(List<LoanAccount> list) {
    if (list.isEmpty()) {
      return Map.of();
    }
    List<Long> ids = list.stream().map(LoanAccount::getId).toList();
    Map<Long, List<Installment>> rows =
        installments.findByLoanIdInOrderByDueDateAscSeqAsc(ids).stream()
            .collect(Collectors.groupingBy(Installment::getLoanId));
    Map<Long, Integer> versionNo =
        versions.findByLoanIdIn(ids).stream()
            .collect(Collectors.toMap(ScheduleVersion::getId, ScheduleVersion::getVersionNo));
    Map<Long, List<InstallmentSnapshot.Part>> parts = activity.partsByInstallment(ids);
    Map<Long, Map<LocalDate, BigDecimal>> received = activity.receivedByDay(ids);
    Set<LocalDate> holidayDates =
        list.stream()
            .map(LoanAccount::getFirstDueDate)
            .min(LocalDate::compareTo)
            .map(holidays::datesFrom)
            .orElse(Set.of());
    Map<Long, LoanState> states = new HashMap<>();
    for (LoanAccount l : list) {
      List<Installment> own = rows.getOrDefault(l.getId(), List.of());
      states.put(
          l.getId(),
          new LoanState(
              l,
              own,
              snapshots(own, versionNo, parts),
              calendarOf(l, holidayDates),
              received.getOrDefault(l.getId(), Map.of())));
    }
    return states;
  }

  /** The live position of a loan state. */
  public LoanPosition position(LoanState s, LocalDate asOf) {
    return position(
        s, s.snapshots(), s.loan().getTotalCollected(), s.receivedByDay().keySet(), asOf);
  }

  /**
   * The position as if {@code amount} were collected on {@code paymentDate} and allocated as {@code
   * allocation} (installment id → amount). Used to preview a collection.
   */
  public LoanPosition positionAfter(
      LoanState s,
      Map<Long, BigDecimal> allocation,
      BigDecimal amount,
      LocalDate paymentDate,
      LocalDate asOf) {
    List<InstallmentSnapshot> snaps =
        s.snapshots().stream()
            .map(i -> {
              BigDecimal extra = allocation.get(i.id());
              return extra == null
                  ? i
                  : i.withPart(new InstallmentSnapshot.Part(paymentDate, extra));
            })
            .toList();
    Set<LocalDate> dates = new HashSet<>(s.receivedByDay().keySet());
    dates.add(paymentDate);
    return position(s, snaps, s.loan().getTotalCollected().add(amount), dates, asOf);
  }

  /**
   * The position at the start of {@code day}: money paid with that payment date is left out. Gives
   * the amount that was due when the collector's day began (E-05 target).
   */
  public LoanPosition positionBefore(LoanState s, LocalDate day) {
    BigDecimal sameDay = s.receivedByDay().getOrDefault(day, BigDecimal.ZERO);
    List<InstallmentSnapshot> snaps =
        s.snapshots().stream().map(i -> i.withoutPartsOn(day)).toList();
    Set<LocalDate> dates = new HashSet<>(s.receivedByDay().keySet());
    dates.remove(day);
    return position(s, snaps, s.loan().getTotalCollected().subtract(sameDay), dates, day);
  }

  /** The balances block of a position, as every loan DTO shows it. */
  public LoanBalances balancesOf(LoanState s, LoanPosition p) {
    return balances(s.loan(), p);
  }

  /** Full admin view of a loan (used by the loan services after a change). */
  @Transactional(readOnly = true)
  public LoanResponse adminView(LoanAccount loan) {
    Customer customer =
        customers
            .findById(loan.getCustomerId())
            .orElseThrow(() -> new NotFoundException("Customer"));
    Employee collector =
        assignmentService.currentCollectors(List.of(customer.getId())).get(customer.getId());
    LoanPosition p = position(loan, time.today());
    LoanResponse.ProductBrief product =
        loan.getProductId() == null
            ? null
            : products
                .findById(loan.getProductId())
                .map(x -> new LoanResponse.ProductBrief(x.getCode(), x.getName()))
                .orElse(null);
    return new LoanResponse(
        loan.getPublicId(),
        loan.getLoanNumber(),
        loan.getLoanType().name(),
        loan.getStatus().name(),
        CustomerBrief.of(customer),
        EmployeeBrief.of(collector),
        product,
        loan.getPricingModel().name(),
        loan.getInputMode() == null ? null : loan.getInputMode().name(),
        loan.getRatePercent(),
        loan.getRepaymentType().name(),
        loan.getTermDays(),
        loan.getOriginalPrincipal(),
        loan.getTopupPrincipalTotal(),
        loan.getContractInterestTotal(),
        Amounts.interestPercent(loan.getContractInterestTotal(), loan.totalPrincipal()),
        loan.getTotalPayable(),
        loan.getInstallmentAmount(),
        loan.getLastInstallmentAmount(),
        loan.getInstallmentCount(),
        loan.getCollectionDays() == null ? null : List.copyOf(loan.collectionDaySet()),
        loan.getGraceDays(),
        loan.getDisbursementDate(),
        loan.getDisbursementMethod().name(),
        loan.getFirstDueDate(),
        loan.getExpectedEndDate(),
        balances(loan, p),
        p.principalRecovered(),
        p.interestRecognized(),
        p.principalOutstanding(),
        p.interestOutstanding(),
        loan.getInterestWaived(),
        loan.getPrincipalWrittenOff(),
        loan.isReadyToClose(),
        loan.getClosedAt(),
        loan.getClosureNote(),
        loan.getWrittenOffAt(),
        loan.getCancelledAt(),
        loan.getCancelReason(),
        loan.getNotes(),
        loan.getCreatedAt(),
        loan.getVersion());
  }

  /** Internal loan id → loan number, for journals and other cross-references. */
  @Transactional(readOnly = true)
  public Map<Long, String> loanNumbers(Collection<Long> loanIds) {
    if (loanIds.isEmpty()) {
      return Map.of();
    }
    return loans.findByIdIn(loanIds).stream()
        .collect(Collectors.toMap(LoanAccount::getId, LoanAccount::getLoanNumber));
  }

  /** Internal id of a loan number (404 if unknown). */
  @Transactional(readOnly = true)
  public Long loanId(String loanNumber) {
    return loans
        .findByLoanNumber(loanNumber)
        .map(LoanAccount::getId)
        .orElseThrow(() -> new NotFoundException("Loan"));
  }

  /** The customer's ACTIVE loans with their live positions (for creation warnings). */
  @Transactional(readOnly = true)
  public Map<LoanAccount, LoanPosition> activeLoansOf(Long customerId, LocalDate asOf) {
    return loans.findByCustomerIdAndStatus(customerId, LoanStatus.ACTIVE).stream()
        .collect(Collectors.toMap(Function.identity(), l -> position(l, asOf)));
  }

  // ------------------------------------------------------------------ internals

  /**
   * The loan if the caller may read it: every loan of a type they view in full, or (collectors) a
   * daily loan of a currently assigned customer. Otherwise 404, audited as a scope denial.
   */
  @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = ScopeDeniedException.class)
  public Access requireReadable(String loanNumber, AuthenticatedUser me, ClientInfo client) {
    LoanAccount loan =
        loans.findByLoanNumber(loanNumber).orElseThrow(() -> new NotFoundException("Loan"));
    if (viewAllTypes(me).contains(loan.getLoanType())) {
      return new Access(loan, true);
    }
    if (me.has(Permissions.LOAN_DAILY_VIEW_ASSIGNED) && loan.getLoanType() == LoanType.DAILY) {
      Long employeeId = scope.employeeIdOf(me).orElse(null);
      if (employeeId != null && assignments.isCurrentlyAssigned(employeeId, loan.getCustomerId())) {
        return new Access(loan, false);
      }
    }
    audit.record(
        AuditEntry.of(AuditAction.ACCESS_DENIED_SCOPE)
            .actor(me.userId(), me.role())
            .entity("LOAN", loan.getLoanNumber())
            .after(Map.of("reason", "NOT_ASSIGNED"))
            .client(client)
            .build());
    throw new ScopeDeniedException("Loan");
  }

  private static Set<LoanType> viewAllTypes(AuthenticatedUser me) {
    return LoanPermissions.viewableTypes(me);
  }

  private Page<LoanListItem> toListItems(Page<LoanAccount> page) {
    Map<Long, LoanState> states = states(page.getContent());
    Map<Long, Customer> byId = customersOf(page.getContent());
    Map<Long, Employee> collectors = assignmentService.currentCollectors(byId.keySet());
    LocalDate today = time.today();
    List<LoanListItem> items =
        page.getContent().stream()
            .map(l -> {
              Customer c = byId.get(l.getCustomerId());
              LoanPosition p = position(states.get(l.getId()), today);
              return new LoanListItem(
                  l.getLoanNumber(),
                  l.getLoanType().name(),
                  l.getStatus().name(),
                  c.getCustomerRef(),
                  c.getFullName(),
                  EmployeeBrief.of(collectors.get(c.getId())),
                  l.getOriginalPrincipal(),
                  l.getTotalPayable(),
                  l.getInstallmentAmount(),
                  l.getDisbursementDate(),
                  l.getExpectedEndDate(),
                  balances(l, p));
            })
            .toList();
    return new PageImpl<>(items, page.getPageable(), page.getTotalElements());
  }

  private CollectorLoanResponse collectorView(LoanAccount loan) {
    Customer c =
        customers
            .findById(loan.getCustomerId())
            .orElseThrow(() -> new NotFoundException("Customer"));
    return collectorView(state(loan), c);
  }

  private CollectorLoanResponse collectorView(LoanState s, Customer c) {
    LoanAccount loan = s.loan();
    LoanPosition p = position(s, time.today());
    return new CollectorLoanResponse(
        loan.getLoanNumber(),
        loan.getStatus().name(),
        c.getPublicId(),
        c.getCustomerRef(),
        c.getFullName(),
        c.getMobile(),
        loan.getTotalPayable(),
        loan.getInstallmentAmount(),
        loan.getLastInstallmentAmount(),
        loan.getInstallmentCount(),
        loan.getCollectionDays() == null ? null : List.copyOf(loan.collectionDaySet()),
        loan.getFirstDueDate(),
        loan.getExpectedEndDate(),
        balances(loan, p));
  }

  private LoanPosition position(
      LoanState s,
      List<InstallmentSnapshot> snaps,
      BigDecimal collected,
      Collection<LocalDate> paymentDates,
      LocalDate asOf) {
    LoanAccount loan = s.loan();
    if (loan.getStatus() == LoanStatus.CANCELLED) {
      return LoanPositionCalculator.cancelled(asOf, loan.getExpectedEndDate());
    }
    return LoanPositionCalculator.calculate(
        new LoanPositionCalculator.Input(
            loan.getLoanType(),
            loan.totalPrincipal(),
            loan.getTotalPayable(),
            collected,
            loan.getInterestWaived(),
            loan.getPrincipalWrittenOff(),
            loan.getInstallmentAmount(),
            loan.getFirstDueDate(),
            loan.getExpectedEndDate(),
            loan.getGraceDays(),
            s.calendar(),
            snaps,
            paymentDates),
        asOf);
  }

  private static LoanBalances balances(LoanAccount loan, LoanPosition p) {
    return new LoanBalances(
        p.asOf(),
        loan.getTotalCollected(),
        p.totalOutstanding(),
        p.dueToday(),
        p.arrears(),
        p.daysPastDue(),
        p.missedInstallments(),
        p.delinquency().name(),
        p.projectedCompletionDate(),
        ChronoUnit.DAYS.between(loan.getExpectedEndDate(), p.projectedCompletionDate()),
        loan.getLastPaymentDate());
  }

  /** Installments as calculator input, with the money paid towards each. */
  private static List<InstallmentSnapshot> snapshots(
      List<Installment> rows,
      Map<Long, Integer> versionNo,
      Map<Long, List<InstallmentSnapshot.Part>> parts) {
    return rows.stream()
        .map(i ->
            new InstallmentSnapshot(
                i.getId(),
                versionNo.getOrDefault(i.getScheduleVersionId(), 1),
                i.getSeq(),
                i.getDueDate(),
                i.payable(),
                parts.getOrDefault(i.getId(), List.of()),
                i.isSuperseded(),
                i.getAdjustmentReason()))
        .toList();
  }

  private static CollectionCalendar calendarOf(LoanAccount loan, Set<LocalDate> holidayDates) {
    return switch (loan.getLoanType()) {
      case DAILY -> CollectionCalendar.daily(loan.collectionDaySet(), holidayDates);
      case WEEKLY -> CollectionCalendar.weekly(loan.getFirstDueDate(), holidayDates);
      case MONTHLY -> CollectionCalendar.monthly(holidayDates);
    };
  }

  private Map<Long, Customer> customersOf(List<LoanAccount> page) {
    return customers
        .findAllById(page.stream().map(LoanAccount::getCustomerId).collect(Collectors.toSet()))
        .stream()
        .collect(Collectors.toMap(Customer::getId, Function.identity()));
  }

  /** Loans whose customer is currently assigned to the employee (by public or internal id). */
  private static Specification<LoanAccount> customerCurrentlyAssignedTo(
      UUID employeePublicId, Long employeeId) {
    return (root, query, cb) -> {
      Subquery<Long> sub = query.subquery(Long.class);
      Root<Assignment> a = sub.from(Assignment.class);
      sub.select(a.get("customer").get("id"))
          .where(
              cb.isNull(a.get("validTo")),
              employeeId != null
                  ? cb.equal(a.get("employee").get("id"), employeeId)
                  : cb.equal(a.get("employee").get("publicId"), employeePublicId));
      return root.get("customerId").in(sub);
    };
  }

  private static LocalDate latest(LocalDate a, LocalDate b, LocalDate c) {
    LocalDate max = a;
    for (LocalDate d : new LocalDate[] {b, c}) {
      if (d != null && d.isAfter(max)) {
        max = d;
      }
    }
    return max;
  }

  static BigDecimal zero() {
    return BigDecimal.ZERO.setScale(2);
  }
}
