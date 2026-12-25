package com.theroyal.collection.service;

import com.theroyal.assignment.repository.AssignmentRepository;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.collection.dto.AllocationLine;
import com.theroyal.collection.dto.PendingResponse;
import com.theroyal.collection.dto.ReceiptListItem;
import com.theroyal.collection.dto.ReceiptResponse;
import com.theroyal.collection.dto.TodayResponse;
import com.theroyal.collection.entity.Payment;
import com.theroyal.collection.entity.PaymentMethod;
import com.theroyal.collection.entity.PaymentStatus;
import com.theroyal.collection.entity.RequestStatus;
import com.theroyal.collection.entity.ReversalRequest;
import com.theroyal.collection.repository.PaymentRecords;
import com.theroyal.collection.repository.PaymentRepository;
import com.theroyal.collection.repository.ReversalRequestRepository;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.customer.entity.Customer;
import com.theroyal.customer.repository.CustomerRepository;
import com.theroyal.employee.entity.Employee;
import com.theroyal.employee.repository.EmployeeRepository;
import com.theroyal.loan.calculation.Amounts;
import com.theroyal.loan.calculation.InstallmentSnapshot;
import com.theroyal.loan.calculation.LoanPosition;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.loan.service.LoanQueryService.LoanState;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.security.Permissions;
import com.theroyal.security.ScopeDeniedException;
import com.theroyal.security.ScopeGuard;
import jakarta.persistence.criteria.Root;
import jakarta.persistence.criteria.Subquery;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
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
import org.springframework.transaction.annotation.Transactional;

/**
 * Read side of collections: receipts, lists and the collector's working lists. Collectors see a
 * receipt they recorded, or any receipt of a loan currently in their scope; the principal/interest
 * split and other collectors' names stay hidden from them (docs/04 §4).
 */
@Service
public class CollectionQueryService {

  public static final Map<String, String> SORT_FIELDS =
      Map.of(
          "paymentDate", "paymentDate",
          "postedAt", "postedAt",
          "amount", "amount",
          "receiptNumber", "receiptNumber");

  /** Longest date range of one list request. */
  static final int MAX_RANGE_DAYS = 366;

  /** Date shortcuts (A-12, E-08); a week starts on Monday. */
  public enum Preset {
    TODAY,
    YESTERDAY,
    WEEK,
    MONTH,
    YEAR
  }

  /** Admin list filters (all optional); ids are public ids. */
  public record Filter(
      LocalDate from,
      LocalDate to,
      Preset preset,
      UUID employeeId,
      UUID customerId,
      LoanType loanType,
      PaymentMethod method,
      PaymentStatus status,
      String q) {}

  private final PaymentRepository payments;
  private final PaymentRecords records;
  private final ReversalRequestRepository requests;
  private final LoanAccountRepository loans;
  private final LoanQueryService loanQueries;
  private final CustomerRepository customers;
  private final EmployeeRepository employees;
  private final AssignmentRepository assignments;
  private final ScopeGuard scope;
  private final AuditService audit;
  private final BusinessTime time;

  public CollectionQueryService(
      PaymentRepository payments,
      PaymentRecords records,
      ReversalRequestRepository requests,
      LoanAccountRepository loans,
      LoanQueryService loanQueries,
      CustomerRepository customers,
      EmployeeRepository employees,
      AssignmentRepository assignments,
      ScopeGuard scope,
      AuditService audit,
      BusinessTime time) {
    this.payments = payments;
    this.records = records;
    this.requests = requests;
    this.loans = loans;
    this.loanQueries = loanQueries;
    this.customers = customers;
    this.employees = employees;
    this.assignments = assignments;
    this.scope = scope;
    this.audit = audit;
    this.time = time;
  }

  // ------------------------------------------------------------------ one receipt

  @Transactional(noRollbackFor = ScopeDeniedException.class)
  public ReceiptResponse detail(String receiptNumber, AuthenticatedUser me, ClientInfo client) {
    return receipt(requireVisible(receiptNumber, me, client), me);
  }

  /**
   * The payment if the caller may see it: everything with {@code COLLECTION_VIEW_ALL}; otherwise
   * their own receipts and receipts of daily loans of currently assigned customers. Else 404,
   * audited as a scope denial.
   */
  @Transactional(noRollbackFor = ScopeDeniedException.class)
  public Payment requireVisible(String receiptNumber, AuthenticatedUser me, ClientInfo client) {
    Payment p =
        payments
            .findByReceiptNumber(receiptNumber)
            .orElseThrow(() -> new NotFoundException("Receipt"));
    if (me.has(Permissions.COLLECTION_VIEW_ALL) || p.getCollectedByUserId() == me.userId()) {
      return p;
    }
    LoanAccount loan = loans.findById(p.getLoanId()).orElseThrow();
    Long employeeId = scope.employeeIdOf(me).orElse(null);
    if (loan.getLoanType() == LoanType.DAILY
        && employeeId != null
        && assignments.isCurrentlyAssigned(employeeId, loan.getCustomerId())) {
      return p;
    }
    audit.record(
        AuditEntry.of(AuditAction.ACCESS_DENIED_SCOPE)
            .actor(me.userId(), me.role())
            .entity("PAYMENT", p.getReceiptNumber())
            .after(Map.of("reason", "NOT_ASSIGNED"))
            .client(client)
            .build());
    throw new ScopeDeniedException("Receipt");
  }

  /** The receipt as the caller may see it. */
  @Transactional(readOnly = true)
  public ReceiptResponse receipt(Payment p, AuthenticatedUser me) {
    boolean full = me.has(Permissions.COLLECTION_VIEW_ALL);
    LoanAccount loan = loans.findById(p.getLoanId()).orElseThrow();
    Customer c = customers.findById(p.getCustomerId()).orElseThrow();
    List<PaymentRecords.AllocationRow> rows =
        records.allocationsOf(List.of(p.getId())).getOrDefault(p.getId(), List.of());
    PaymentRecords.ReversalRow reversal = records.reversalsOf(List.of(p.getId())).get(p.getId());
    Set<Long> userIds = new HashSet<>(List.of(p.getCollectedByUserId()));
    if (reversal != null) {
      userIds.add(reversal.reversedBy());
    }
    Map<Long, String> names = records.userNames(userIds);
    boolean mine = p.getCollectedByUserId() == me.userId();
    String pendingRequest =
        requests
            .findByPaymentIdAndStatus(p.getId(), RequestStatus.PENDING)
            .map(r -> r.getPublicId().toString())
            .orElse(null);
    return new ReceiptResponse(
        p.getReceiptNumber(),
        p.getStatus().name(),
        p.getPaymentDate(),
        p.getPostedAt(),
        p.getAmount(),
        p.getOutstandingAfter(),
        p.getMethod().name(),
        p.getReferenceNo(),
        p.getNotes(),
        p.isBackdated(),
        p.getBackdateReason(),
        loan.getLoanNumber(),
        loan.getLoanType().name(),
        c.getPublicId(),
        c.getCustomerRef(),
        c.getFullName(),
        full || mine ? names.get(p.getCollectedByUserId()) : null,
        mine,
        full ? p.getPrincipalPortion() : null,
        full ? p.getInterestPortion() : null,
        rows.stream().map(a -> line(a, p.getPaymentDate())).toList(),
        reversal == null
            ? null
            : new ReceiptResponse.Reversal(
                reversal.reversedAt(),
                reversal.reason(),
                full ? names.get(reversal.reversedBy()) : null),
        full || mine ? pendingRequest : null);
  }

  static AllocationLine line(PaymentRecords.AllocationRow a, LocalDate paymentDate) {
    return new AllocationLine(
        a.seq(), a.versionNo(), a.dueDate(), a.amount(), kind(a.dueDate(), paymentDate), false);
  }

  /** ARREARS, DUE_TODAY or ADVANCE, relative to the payment date. */
  static String kind(LocalDate dueDate, LocalDate paymentDate) {
    int c = dueDate.compareTo(paymentDate);
    return c < 0 ? "ARREARS" : c == 0 ? "DUE_TODAY" : "ADVANCE";
  }

  // ------------------------------------------------------------------ lists

  /** All collections (A-12). Without dates the list shows today. */
  @Transactional(readOnly = true)
  public Page<ReceiptListItem> list(Filter f, Pageable pageable, AuthenticatedUser me) {
    LocalDate[] range = range(f.from(), f.to(), f.preset());
    Specification<Payment> spec = between(range[0], range[1]);
    if (f.employeeId() != null) {
      Long employeeId = employees.findByPublicId(f.employeeId()).map(Employee::getId).orElse(-1L);
      spec = spec.and((root, query, cb) -> cb.equal(root.get("collectorEmployeeId"), employeeId));
    }
    if (f.customerId() != null) {
      Long customerId = customers.findByPublicId(f.customerId()).map(Customer::getId).orElse(-1L);
      spec = spec.and((root, query, cb) -> cb.equal(root.get("customerId"), customerId));
    }
    if (f.loanType() != null) {
      spec =
          spec.and((root, query, cb) -> {
            Subquery<Long> sub = query.subquery(Long.class);
            Root<LoanAccount> l = sub.from(LoanAccount.class);
            sub.select(l.get("id")).where(cb.equal(l.get("loanType"), f.loanType()));
            return root.get("loanId").in(sub);
          });
    }
    if (f.method() != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("method"), f.method()));
    }
    if (f.status() != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("status"), f.status()));
    }
    String q = Texts.clean(f.q());
    if (q != null) {
      String like = Texts.likeContains(q.toLowerCase(Locale.ROOT));
      spec =
          spec.and((root, query, cb) -> {
            Subquery<Long> byLoan = query.subquery(Long.class);
            Root<LoanAccount> l = byLoan.from(LoanAccount.class);
            byLoan.select(l.get("id")).where(cb.like(cb.lower(l.get("loanNumber")), like, '\\'));
            Subquery<Long> byCustomer = query.subquery(Long.class);
            Root<Customer> c = byCustomer.from(Customer.class);
            byCustomer
                .select(c.get("id"))
                .where(
                    cb.or(
                        cb.like(cb.lower(c.get("fullName")), like, '\\'),
                        cb.like(cb.lower(c.get("customerRef")), like, '\\')));
            return cb.or(
                cb.like(cb.lower(root.get("receiptNumber")), like, '\\'),
                root.get("loanId").in(byLoan),
                root.get("customerId").in(byCustomer));
          });
    }
    return items(payments.findAll(spec, pageable), me);
  }

  /** The caller's own receipts (E-08), also after the customer was reassigned. */
  @Transactional(readOnly = true)
  public Page<ReceiptListItem> mine(
      LocalDate from,
      LocalDate to,
      Preset preset,
      PaymentMethod method,
      String q,
      Pageable pageable,
      AuthenticatedUser me) {
    LocalDate[] range = range(from, to, preset);
    Specification<Payment> spec =
        between(range[0], range[1])
            .and((root, query, cb) -> cb.equal(root.get("collectedByUserId"), me.userId()));
    if (method != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("method"), method));
    }
    String text = Texts.clean(q);
    if (text != null) {
      String like = Texts.likeContains(text.toLowerCase(Locale.ROOT));
      spec =
          spec.and((root, query, cb) -> {
            Subquery<Long> byCustomer = query.subquery(Long.class);
            Root<Customer> c = byCustomer.from(Customer.class);
            byCustomer
                .select(c.get("id"))
                .where(
                    cb.or(
                        cb.like(cb.lower(c.get("fullName")), like, '\\'),
                        cb.like(cb.lower(c.get("customerRef")), like, '\\')));
            return cb.or(
                cb.like(cb.lower(root.get("receiptNumber")), like, '\\'),
                root.get("customerId").in(byCustomer));
          });
    }
    return items(payments.findAll(spec, pageable), me);
  }

  /** Payments of one loan, newest first (A-10, E-06). Same access as the loan itself. */
  @Transactional(noRollbackFor = ScopeDeniedException.class)
  public List<ReceiptListItem> loanPayments(
      String loanNumber, AuthenticatedUser me, ClientInfo client) {
    LoanAccount loan = loanQueries.requireReadable(loanNumber, me, client).loan();
    List<Payment> list = payments.findByLoanIdOrderByPostedAtDescIdDesc(loan.getId());
    return items(new PageImpl<>(list), me).getContent();
  }

  private Page<ReceiptListItem> items(Page<Payment> page, AuthenticatedUser me) {
    List<Payment> list = page.getContent();
    if (list.isEmpty()) {
      return page.map(p -> null);
    }
    boolean full = me.has(Permissions.COLLECTION_VIEW_ALL);
    Map<Long, LoanAccount> loanById =
        loans.findByIdIn(list.stream().map(Payment::getLoanId).collect(Collectors.toSet())).stream()
            .collect(Collectors.toMap(LoanAccount::getId, Function.identity()));
    Map<Long, Customer> customerById =
        customers
            .findAllById(list.stream().map(Payment::getCustomerId).collect(Collectors.toSet()))
            .stream()
            .collect(Collectors.toMap(Customer::getId, Function.identity()));
    Map<Long, String> names =
        records.userNames(
            list.stream().map(Payment::getCollectedByUserId).collect(Collectors.toSet()));
    Set<Long> requested =
        requests.findByPaymentIdIn(list.stream().map(Payment::getId).toList()).stream()
            .filter(ReversalRequest::isPending)
            .map(ReversalRequest::getPaymentId)
            .collect(Collectors.toSet());
    return page.map(p -> {
      LoanAccount l = loanById.get(p.getLoanId());
      Customer c = customerById.get(p.getCustomerId());
      boolean mine = p.getCollectedByUserId() == me.userId();
      return new ReceiptListItem(
          p.getReceiptNumber(),
          p.getStatus().name(),
          p.getPaymentDate(),
          p.getPostedAt(),
          p.getAmount(),
          p.getMethod().name(),
          p.isBackdated(),
          l.getLoanNumber(),
          l.getLoanType().name(),
          c.getCustomerRef(),
          c.getFullName(),
          full || mine ? names.get(p.getCollectedByUserId()) : null,
          mine,
          (full || mine) && requested.contains(p.getId()));
    });
  }

  private static Specification<Payment> between(LocalDate from, LocalDate to) {
    return (root, query, cb) -> cb.between(root.get("paymentDate"), from, to);
  }

  /** Resolves the date range: a preset wins; otherwise from/to, defaulting to today. */
  LocalDate[] range(LocalDate from, LocalDate to, Preset preset) {
    LocalDate today = time.today();
    if (preset != null) {
      return switch (preset) {
        case TODAY -> new LocalDate[] {today, today};
        case YESTERDAY -> new LocalDate[] {today.minusDays(1), today.minusDays(1)};
        case WEEK ->
            new LocalDate[] {today.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY)), today};
        case MONTH -> new LocalDate[] {today.withDayOfMonth(1), today};
        case YEAR -> new LocalDate[] {today.withDayOfYear(1), today};
      };
    }
    LocalDate end = to != null ? to : (from != null ? from : today);
    LocalDate start = from != null ? from : end;
    if (end.isBefore(start)) {
      throw ValidationFailedException.of("to", "must not be before 'from'");
    }
    if (ChronoUnit.DAYS.between(start, end) >= MAX_RANGE_DAYS) {
      throw ValidationFailedException.of(
          "to", "the range can be at most " + MAX_RANGE_DAYS + " days");
    }
    return new LocalDate[] {start, end};
  }

  // ------------------------------------------------------------------ collector working lists

  /** E-05: due today (plus arrears) or paid today, on the caller's assigned daily loans. */
  @Transactional(readOnly = true)
  public TodayResponse today(AuthenticatedUser me) {
    LocalDate today = time.today();
    List<Portfolio> portfolio = portfolio(me);
    List<TodayResponse.Item> items = new ArrayList<>();
    List<Long> loanIds = new ArrayList<>();
    for (Portfolio x : portfolio) {
      BigDecimal collectedToday = x.state().receivedByDay().getOrDefault(today, Amounts.ZERO);
      BigDecimal dueAtStart = loanQueries.positionBefore(x.state(), today).dueToday();
      if (dueAtStart.signum() == 0 && collectedToday.signum() == 0) {
        continue;
      }
      LoanPosition now = x.now();
      String state =
          now.dueToday().signum() == 0
              ? "DONE"
              : collectedToday.signum() > 0 ? "PARTIAL" : "TO_COLLECT";
      loanIds.add(x.loan().getId());
      items.add(
          new TodayResponse.Item(
              x.loan().getLoanNumber(),
              x.customer().getPublicId(),
              x.customer().getCustomerRef(),
              x.customer().getFullName(),
              x.customer().getArea(),
              x.customer().getMobile(),
              x.loan().getInstallmentAmount(),
              dueAtStart,
              collectedToday,
              now.dueToday(),
              now.arrears(),
              now.totalOutstanding(),
              now.daysPastDue(),
              now.delinquency().name(),
              state));
    }
    items.sort(
        Comparator.comparing((TodayResponse.Item i) ->
                i.area() == null ? "￿" : i.area().toLowerCase(Locale.ROOT))
            .thenComparing(i -> i.customerName().toLowerCase(Locale.ROOT)));
    int receipts =
        loanIds.isEmpty()
            ? 0
            : payments
                .findByLoanIdInAndPaymentDateAndStatus(loanIds, today, PaymentStatus.POSTED)
                .size();
    BigDecimal target = sum(items, TodayResponse.Item::dueAtStart);
    BigDecimal collected = sum(items, TodayResponse.Item::collectedToday);
    BigDecimal remaining = sum(items, TodayResponse.Item::dueNow);
    int done = (int) items.stream().filter(i -> i.state().equals("DONE")).count();
    return new TodayResponse(
        today,
        new TodayResponse.Summary(
            target, collected, remaining, receipts, items.size() - done, done),
        items);
  }

  /**
   * E-07: every assigned active daily loan with arrears. {@code only}: MISSED (all arrears within
   * grace) or OVERDUE (some beyond grace); {@code sort}: dpd (default), pending or area.
   */
  @Transactional(readOnly = true)
  public PendingResponse pending(AuthenticatedUser me, String only, String sort) {
    LocalDate today = time.today();
    List<PendingResponse.Item> items = new ArrayList<>();
    for (Portfolio x : portfolio(me)) {
      LoanPosition now = x.now();
      if (now.arrears().signum() == 0) {
        continue;
      }
      boolean overdue = now.daysPastDue() > x.loan().getGraceDays();
      if (("MISSED".equalsIgnoreCase(only) && overdue)
          || ("OVERDUE".equalsIgnoreCase(only) && !overdue)) {
        continue;
      }
      LocalDate oldest =
          x.state().snapshots().stream()
              .filter(i -> !i.superseded() && i.remaining().signum() > 0)
              .map(InstallmentSnapshot::dueDate)
              .filter(d -> d.isBefore(today))
              .min(LocalDate::compareTo)
              .orElse(null);
      items.add(
          new PendingResponse.Item(
              x.loan().getLoanNumber(),
              x.customer().getPublicId(),
              x.customer().getCustomerRef(),
              x.customer().getFullName(),
              x.customer().getArea(),
              x.customer().getMobile(),
              x.loan().getInstallmentAmount(),
              now.arrears(),
              now.missedInstallments(),
              oldest,
              now.daysPastDue(),
              now.delinquency().name(),
              now.dueToday(),
              now.totalOutstanding(),
              x.loan().getLastPaymentDate()));
    }
    Comparator<PendingResponse.Item> order =
        switch (sort == null ? "dpd" : sort.toLowerCase(Locale.ROOT)) {
          case "pending" -> Comparator.comparing(PendingResponse.Item::pending).reversed();
          case "area" ->
              Comparator.comparing((PendingResponse.Item i) ->
                  i.area() == null ? "￿" : i.area().toLowerCase(Locale.ROOT));
          case "dpd" -> Comparator.comparingInt(PendingResponse.Item::daysPastDue).reversed();
          default -> throw ValidationFailedException.of("sort", "must be dpd, pending or area");
        };
    items.sort(order.thenComparing(i -> i.customerName().toLowerCase(Locale.ROOT)));
    return new PendingResponse(sum(items, PendingResponse.Item::pending), items.size(), items);
  }

  private record Portfolio(
      LoanAccount loan, Customer customer, LoanState state, LoanPosition now) {}

  private List<Portfolio> portfolio(AuthenticatedUser me) {
    Long employeeId = scope.employeeIdOf(me).orElse(null);
    if (employeeId == null) {
      return List.of();
    }
    List<LoanAccount> list = loanQueries.assignedActiveDailyLoans(employeeId);
    Map<Long, LoanState> states = loanQueries.states(list);
    Map<Long, Customer> byId =
        customers
            .findAllById(list.stream().map(LoanAccount::getCustomerId).collect(Collectors.toSet()))
            .stream()
            .collect(Collectors.toMap(Customer::getId, Function.identity()));
    LocalDate today = time.today();
    return list.stream()
        .map(l -> {
          LoanState s = states.get(l.getId());
          return new Portfolio(l, byId.get(l.getCustomerId()), s, loanQueries.position(s, today));
        })
        .toList();
  }

  private static <T> BigDecimal sum(Collection<T> items, Function<T, BigDecimal> f) {
    return items.stream().map(f).reduce(Amounts.ZERO, BigDecimal::add);
  }
}
