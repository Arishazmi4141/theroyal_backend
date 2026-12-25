package com.theroyal.loan.weekly;

import com.theroyal.common.api.ApiErrorResponse.FieldDetail;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.common.text.Texts;
import com.theroyal.customer.dto.CustomerBrief;
import com.theroyal.customer.entity.Customer;
import com.theroyal.customer.repository.CustomerRepository;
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
import com.theroyal.loan.dto.TermLoanPreview;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.service.LoanOrigination;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.loan.service.PlannedLoan;
import com.theroyal.loanproduct.entity.LoanProduct;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.settings.service.HolidayService;
import com.theroyal.settings.service.SettingsService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Weekly loans, admin only (FR-WL, spec §4.3): FLAT_TOTAL pricing, one installment every 7 days
 * from the first due date; a due date on a holiday moves to the next non-holiday day while the
 * weekly anchor is kept. Collected by an admin; employees have no access.
 */
@Service
public class WeeklyLoanService {

  static final String ENDPOINT = "POST /api/v1/loans/weekly";

  private final CustomerRepository customers;
  private final LoanOrigination origination;
  private final LoanQueryService queries;
  private final IdempotencyService idempotency;
  private final SettingsService settings;
  private final HolidayService holidays;

  public WeeklyLoanService(
      CustomerRepository customers,
      LoanOrigination origination,
      LoanQueryService queries,
      IdempotencyService idempotency,
      SettingsService settings,
      HolidayService holidays) {
    this.customers = customers;
    this.origination = origination;
    this.queries = queries;
    this.idempotency = idempotency;
    this.settings = settings;
    this.holidays = holidays;
  }

  /** Everything decided for a request; shared by preview and create. */
  private record Plan(
      Customer customer,
      LoanProduct product,
      Pricing pricing,
      BigDecimal ratePercent,
      Schedule schedule,
      List<LocalDate> anchors,
      int graceDays,
      LocalDate disbursementDate,
      Map<String, String> warnings) {}

  @Transactional(readOnly = true)
  public TermLoanPreview preview(WeeklyLoanRequest r) {
    Customer customer =
        customers
            .findByPublicId(r.customerId())
            .orElseThrow(() -> new NotFoundException("Customer"));
    return (TermLoanPreview) planned(r, customer, null).preview();
  }

  /** Create + disburse, exactly once per idempotency key. */
  @Transactional
  public IdempotencyService.Result create(
      WeeklyLoanRequest r, UUID idempotencyKey, AuthenticatedUser actor, ClientInfo client) {
    return idempotency.execute(
        actor.userId(), idempotencyKey, ENDPOINT, r, () -> doCreate(r, actor, client));
  }

  private LoanResponse doCreate(WeeklyLoanRequest r, AuthenticatedUser actor, ClientInfo client) {
    Customer customer =
        customers
            .findByPublicIdForUpdate(r.customerId())
            .orElseThrow(() -> new NotFoundException("Customer"));
    PlannedLoan planned = planned(r, customer, null);
    LoanOrigination.requireAcknowledged(planned.warnings(), r.acknowledgedWarnings());
    LoanOrigination.Opened opened = origination.open(planned.opening(), actor, client);
    return queries.adminView(opened.loan());
  }

  /**
   * Plans a weekly loan for {@code customer}.
   *
   * @param renewing the loan a renewal replaces, or null for a new loan
   */
  public PlannedLoan planned(WeeklyLoanRequest r, Customer customer, LoanAccount renewing) {
    Plan plan = plan(r, customer, renewing);
    Pricing p = plan.pricing();
    LoanOrigination.Opening opening =
        new LoanOrigination.Opening(
            customer,
            plan.product(),
            new LoanAccount.Contract(
                LoanType.WEEKLY,
                PricingModel.FLAT_TOTAL,
                r.inputMode(),
                plan.ratePercent(),
                RepaymentType.INSTALLMENTS,
                p.principal(),
                p.interest(),
                p.totalPayable(),
                p.installmentAmount(),
                p.lastInstallmentAmount(),
                p.installmentCount(),
                null,
                plan.graceDays(),
                null,
                plan.disbursementDate(),
                r.disbursementMethod(),
                plan.schedule().firstDueDate(),
                plan.schedule().expectedEndDate()),
            plan.schedule(),
            Texts.cleanMultiline(r.notes()),
            plan.warnings().keySet(),
            Map.of());
    TermLoanPreview preview =
        new TermLoanPreview(
            CustomerBrief.of(customer),
            plan.product() == null
                ? null
                : new LoanResponse.ProductBrief(plan.product().getCode(), plan.product().getName()),
            LoanType.WEEKLY.name(),
            PricingModel.FLAT_TOTAL.name(),
            r.inputMode().name(),
            RepaymentType.INSTALLMENTS.name(),
            p.principal(),
            p.interest(),
            p.interestPercent(),
            p.totalPayable(),
            plan.ratePercent(),
            null,
            p.installmentAmount(),
            p.lastInstallmentAmount(),
            p.installmentCount(),
            null,
            plan.graceDays(),
            plan.disbursementDate(),
            r.disbursementMethod().name(),
            plan.schedule().firstDueDate(),
            plan.schedule().expectedEndDate(),
            TermLoanPreview.shifts(plan.anchors(), plan.schedule()),
            TermLoanPreview.warnings(plan.warnings()),
            TermLoanPreview.lines(plan.schedule()));
    return new PlannedLoan(opening, plan.warnings(), preview, PlannedLoan.NOTHING);
  }

  private Plan plan(WeeklyLoanRequest r, Customer customer, LoanAccount renewing) {
    LoanOrigination.requireActive(customer);
    LoanProduct product = origination.product(r.productCode(), LoanType.WEEKLY);
    List<FieldDetail> errors = new ArrayList<>();
    LocalDate disbursement =
        origination.disbursementDate(r.disbursementDate(), errors, renewing != null);
    if (r.firstDueDate().isBefore(disbursement)) {
      errors.add(new FieldDetail("firstDueDate", "must not be before the disbursement date"));
    }
    Integer weeks =
        r.installmentCount() != null
            ? r.installmentCount()
            : product == null ? null : product.getDefaultInstallmentCount();
    if (weeks == null) {
      errors.add(new FieldDetail("installmentCount", "is required"));
    }
    BigDecimal rate =
        r.inputMode() != FlatInputMode.RATE
            ? null
            : r.ratePercent() != null
                ? r.ratePercent()
                : product == null ? null : product.getDefaultRatePercent();
    BigDecimal value =
        switch (r.inputMode()) {
          case TOTAL -> r.totalPayable();
          case INSTALLMENT -> r.installmentAmount();
          case RATE -> rate;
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
    List<LocalDate> anchors;
    try {
      pricing = PricingCalculator.flatTotal(r.principal(), weeks, r.inputMode(), value);
      anchors = ScheduleDates.weeklyAnchors(r.firstDueDate(), weeks);
      schedule =
          Schedule.of(
              pricing,
              ScheduleDates.weekly(r.firstDueDate(), weeks, holidays.datesFrom(r.firstDueDate())));
    } catch (IllegalTermsException e) {
      throw ValidationFailedException.of(e.field(), e.getMessage());
    }
    LoanOrigination.checkProductLimits(product, pricing, valueField);
    int grace =
        product != null ? product.getGraceDays() : settings.loanDefaults().weekly().graceDays();
    return new Plan(
        customer,
        product,
        pricing,
        rate,
        schedule,
        anchors,
        grace,
        disbursement,
        origination.commonWarnings(
            pricing,
            disbursement,
            customer.getId(),
            "weekly amount",
            renewing == null ? null : renewing.getId()));
  }

  private static String valueField(FlatInputMode mode) {
    return switch (mode) {
      case TOTAL -> "totalPayable";
      case INSTALLMENT -> "installmentAmount";
      case RATE -> "ratePercent";
    };
  }
}
