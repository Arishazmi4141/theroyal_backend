package com.theroyal.loan.daily;

import com.theroyal.assignment.service.AssignmentService;
import com.theroyal.common.api.ApiErrorResponse.FieldDetail;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.common.text.Texts;
import com.theroyal.customer.dto.CustomerBrief;
import com.theroyal.customer.entity.Customer;
import com.theroyal.customer.repository.CustomerRepository;
import com.theroyal.employee.dto.EmployeeBrief;
import com.theroyal.employee.entity.Employee;
import com.theroyal.loan.calculation.IllegalTermsException;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.calculation.Pricing;
import com.theroyal.loan.calculation.PricingCalculator;
import com.theroyal.loan.calculation.PricingCalculator.FlatInputMode;
import com.theroyal.loan.calculation.PricingModel;
import com.theroyal.loan.calculation.RepaymentType;
import com.theroyal.loan.calculation.Schedule;
import com.theroyal.loan.calculation.ScheduleDates;
import com.theroyal.loan.dto.LoanResponse;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.service.LoanOrigination;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.loan.service.PlannedLoan;
import com.theroyal.loanproduct.entity.LoanProduct;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.settings.service.HolidayService;
import com.theroyal.settings.service.SettingsService;
import com.theroyal.settings.value.LoanDefaults;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Daily loans: preview and create + disburse (FR-DL, spec §4.1–§4.2, CLAUDE.md §5.3). Creation is
 * one transaction: loan, schedule version 1, installments, disbursement journal, collector
 * assignment and audit; with an idempotency key so a retried request cannot lend twice.
 */
@Service
public class DailyLoanService {

  static final String ENDPOINT = "POST /api/v1/loans/daily";

  private final CustomerRepository customers;
  private final LoanOrigination origination;
  private final LoanQueryService queries;
  private final AssignmentService assignments;
  private final IdempotencyService idempotency;
  private final SettingsService settings;
  private final HolidayService holidays;

  public DailyLoanService(
      CustomerRepository customers,
      LoanOrigination origination,
      LoanQueryService queries,
      AssignmentService assignments,
      IdempotencyService idempotency,
      SettingsService settings,
      HolidayService holidays) {
    this.customers = customers;
    this.origination = origination;
    this.queries = queries;
    this.assignments = assignments;
    this.idempotency = idempotency;
    this.settings = settings;
    this.holidays = holidays;
  }

  /** Everything decided for a request; shared by preview and create. */
  private record Plan(
      Customer customer,
      LoanProduct product,
      Employee currentCollector,
      Employee collector,
      Pricing pricing,
      Schedule schedule,
      Set<DayOfWeek> collectionDays,
      int graceDays,
      LocalDate disbursementDate,
      LocalDate firstDueDate,
      List<LocalDate> holidaysSkipped,
      Map<String, String> warnings) {}

  @Transactional(readOnly = true)
  public DailyLoanPreview preview(DailyLoanRequest r) {
    Customer customer =
        customers
            .findByPublicId(r.customerId())
            .orElseThrow(() -> new NotFoundException("Customer"));
    return (DailyLoanPreview) planned(r, customer, null).preview();
  }

  /** Create + disburse, exactly once per idempotency key. */
  @Transactional
  public IdempotencyService.Result create(
      DailyLoanRequest r, UUID idempotencyKey, AuthenticatedUser actor, ClientInfo client) {
    return idempotency.execute(
        actor.userId(), idempotencyKey, ENDPOINT, r, () -> doCreate(r, actor, client));
  }

  private LoanResponse doCreate(DailyLoanRequest r, AuthenticatedUser actor, ClientInfo client) {
    Customer customer =
        customers
            .findByPublicIdForUpdate(r.customerId())
            .orElseThrow(() -> new NotFoundException("Customer"));
    PlannedLoan planned = planned(r, customer, null);
    LoanOrigination.requireAcknowledged(planned.warnings(), r.acknowledgedWarnings());
    LoanOrigination.Opened opened = origination.open(planned.opening(), actor, client);
    planned.afterOpen().run(opened.loan(), actor, client);
    return queries.adminView(opened.loan());
  }

  /**
   * Plans a daily loan for {@code customer}: terms, schedule, warnings, preview and the collector
   * change to make once it is opened.
   *
   * @param renewing the loan a renewal replaces, or null for a new loan
   */
  public PlannedLoan planned(DailyLoanRequest r, Customer customer, LoanAccount renewing) {
    Plan plan = plan(r, customer, renewing);
    Pricing pricing = plan.pricing();
    LoanOrigination.Opening opening =
        new LoanOrigination.Opening(
            customer,
            plan.product(),
            new LoanAccount.Contract(
                LoanType.DAILY,
                PricingModel.FLAT_TOTAL,
                r.inputMode(),
                r.inputMode() == FlatInputMode.RATE ? rate(r, plan.product()) : null,
                RepaymentType.INSTALLMENTS,
                pricing.principal(),
                pricing.interest(),
                pricing.totalPayable(),
                pricing.installmentAmount(),
                pricing.lastInstallmentAmount(),
                pricing.installmentCount(),
                plan.collectionDays(),
                plan.graceDays(),
                null,
                plan.disbursementDate(),
                r.disbursementMethod(),
                plan.firstDueDate(),
                plan.schedule().expectedEndDate()),
            plan.schedule(),
            Texts.cleanMultiline(r.notes()),
            plan.warnings().keySet(),
            Map.of());
    PlannedLoan.AfterOpen afterOpen =
        plan.collector() != null && plan.collector() != plan.currentCollector()
            ? (loan, actor, client) ->
                assignments.change(
                    customer,
                    plan.collector(),
                    "Collector for loan " + loan.getLoanNumber(),
                    actor.userId(),
                    client)
            : PlannedLoan.NOTHING;
    return new PlannedLoan(opening, plan.warnings(), toPreview(r, plan), afterOpen);
  }

  // ------------------------------------------------------------------ planning

  private Plan plan(DailyLoanRequest r, Customer customer, LoanAccount renewing) {
    LoanOrigination.requireActive(customer);
    LoanDefaults.Daily defaults = settings.loanDefaults().daily();
    LoanProduct product = origination.product(r.productCode(), LoanType.DAILY);
    List<FieldDetail> errors = new ArrayList<>();

    LocalDate disbursement =
        origination.disbursementDate(r.disbursementDate(), errors, renewing != null);
    LocalDate firstDue =
        r.firstDueDate() != null
            ? r.firstDueDate()
            : disbursement.plusDays(defaults.firstDueOffsetDays());
    if (firstDue.isBefore(disbursement)) {
      errors.add(new FieldDetail("firstDueDate", "must not be before the disbursement date"));
    }
    Integer count =
        r.installmentCount() != null
            ? r.installmentCount()
            : product == null ? null : product.getDefaultInstallmentCount();
    if (count == null) {
      errors.add(new FieldDetail("installmentCount", "is required"));
    }
    Set<DayOfWeek> days;
    if (r.collectionDays() != null) {
      days =
          r.collectionDays().isEmpty() || r.collectionDays().stream().anyMatch(Objects::isNull)
              ? null
              : EnumSet.copyOf(r.collectionDays());
      if (days == null) {
        errors.add(new FieldDetail("collectionDays", "choose at least one collection day"));
      }
    } else if (product != null) {
      days = product.collectionDaySet();
    } else {
      days = EnumSet.copyOf(defaults.collectionDays());
    }
    BigDecimal value =
        switch (r.inputMode()) {
          case TOTAL -> r.totalPayable();
          case INSTALLMENT -> r.installmentAmount();
          case RATE -> rate(r, product);
        };
    String valueField = valueField(r.inputMode());
    if (value == null) {
      errors.add(new FieldDetail(valueField, "is required for input mode " + r.inputMode()));
    }
    if (!errors.isEmpty()) {
      throw new ValidationFailedException(errors);
    }

    Pricing pricing;
    Schedule schedule;
    try {
      pricing = PricingCalculator.flatTotal(r.principal(), count, r.inputMode(), value);
      Set<LocalDate> holidayDates = holidays.datesFrom(firstDue);
      schedule = Schedule.of(pricing, ScheduleDates.daily(firstDue, count, days, holidayDates));
    } catch (IllegalTermsException e) {
      throw ValidationFailedException.of(e.field(), e.getMessage());
    }
    LoanOrigination.checkProductLimits(product, pricing, valueField);

    Set<LocalDate> scheduled =
        schedule.lines().stream().map(Schedule.Line::dueDate).collect(Collectors.toSet());
    List<LocalDate> skipped =
        holidays.datesFrom(firstDue).stream()
            .filter(h -> !h.isAfter(schedule.expectedEndDate()))
            .filter(h -> days.contains(h.getDayOfWeek()) && !scheduled.contains(h))
            .sorted()
            .toList();

    Employee current =
        assignments.currentCollectors(List.of(customer.getId())).get(customer.getId());
    Employee collector = current;
    if (r.collectorEmployeeId() != null) {
      collector = assignments.activeEmployee(r.collectorEmployeeId(), "collectorEmployeeId");
      if (current != null && current.getId().equals(collector.getId())) {
        collector = current;
      }
    }

    Map<String, String> warnings =
        origination.commonWarnings(
            pricing,
            disbursement,
            customer.getId(),
            "daily amount",
            renewing == null ? null : renewing.getId());
    if (collector == null) {
      warnings.put(
          "NO_COLLECTOR", "The customer has no collector; only an admin can record collections.");
    } else if (current != collector) {
      warnings.put(
          "COLLECTOR_CHANGES",
          "The customer's collector becomes "
              + collector.getFullName()
              + (current == null ? "." : " (was " + current.getFullName() + ")."));
    }
    int grace = product != null ? product.getGraceDays() : defaults.graceDays();
    return new Plan(
        customer,
        product,
        current,
        collector,
        pricing,
        schedule,
        days,
        grace,
        disbursement,
        firstDue,
        skipped,
        warnings);
  }

  private static BigDecimal rate(DailyLoanRequest r, LoanProduct product) {
    if (r.ratePercent() != null) {
      return r.ratePercent();
    }
    return product == null ? null : product.getDefaultRatePercent();
  }

  private static String valueField(FlatInputMode mode) {
    return switch (mode) {
      case TOTAL -> "totalPayable";
      case INSTALLMENT -> "installmentAmount";
      case RATE -> "ratePercent";
    };
  }

  private DailyLoanPreview toPreview(DailyLoanRequest r, Plan plan) {
    Pricing p = plan.pricing();
    List<Schedule.Line> lines = plan.schedule().lines();
    List<DailyLoanPreview.Line> preview = new ArrayList<>();
    for (Schedule.Line l : lines) {
      if (l.seq() <= 10 || l.seq() > lines.size() - 3) {
        preview.add(new DailyLoanPreview.Line(l.seq(), l.dueDate(), l.amount()));
      }
    }
    return new DailyLoanPreview(
        CustomerBrief.of(plan.customer()),
        plan.product() == null
            ? null
            : new LoanResponse.ProductBrief(plan.product().getCode(), plan.product().getName()),
        EmployeeBrief.of(plan.collector()),
        p.principal(),
        p.interest(),
        p.interestPercent(),
        p.totalPayable(),
        p.installmentAmount(),
        p.lastInstallmentAmount(),
        p.installmentCount(),
        List.copyOf(EnumSet.copyOf(plan.collectionDays())),
        plan.graceDays(),
        plan.disbursementDate(),
        r.disbursementMethod().name(),
        plan.firstDueDate(),
        plan.schedule().expectedEndDate(),
        plan.holidaysSkipped(),
        plan.warnings().entrySet().stream()
            .map(e -> new DailyLoanPreview.Warning(e.getKey(), e.getValue()))
            .toList(),
        preview);
  }
}
