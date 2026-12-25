package com.theroyal.loan.monthly;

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
import com.theroyal.settings.value.LoanDefaults;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Monthly loans, admin only (FR-ML, spec §4.4): FIXED_TOTAL, MONTHLY_RATE (flat, Q-31), FIXED_
 * INTEREST or CUSTOM pricing; a single bullet repayment or monthly installments anchored to the
 * first due date's day of month. Collected by an admin; employees have no access.
 */
@Service
public class MonthlyLoanService {

  static final String ENDPOINT = "POST /api/v1/loans/monthly";

  private final CustomerRepository customers;
  private final LoanOrigination origination;
  private final LoanQueryService queries;
  private final IdempotencyService idempotency;
  private final SettingsService settings;
  private final HolidayService holidays;

  public MonthlyLoanService(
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
      PricingModel pricingModel,
      RepaymentType repaymentType,
      Pricing pricing,
      BigDecimal ratePercent,
      Integer months,
      Integer termDays,
      Schedule schedule,
      List<LocalDate> anchors,
      int graceDays,
      LocalDate disbursementDate,
      Map<String, String> warnings) {}

  @Transactional(readOnly = true)
  public TermLoanPreview preview(MonthlyLoanRequest r) {
    Customer customer =
        customers
            .findByPublicId(r.customerId())
            .orElseThrow(() -> new NotFoundException("Customer"));
    return (TermLoanPreview) planned(r, customer, null).preview();
  }

  /** Create + disburse, exactly once per idempotency key. */
  @Transactional
  public IdempotencyService.Result create(
      MonthlyLoanRequest r, UUID idempotencyKey, AuthenticatedUser actor, ClientInfo client) {
    return idempotency.execute(
        actor.userId(), idempotencyKey, ENDPOINT, r, () -> doCreate(r, actor, client));
  }

  private LoanResponse doCreate(MonthlyLoanRequest r, AuthenticatedUser actor, ClientInfo client) {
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
   * Plans a monthly loan for {@code customer}.
   *
   * @param renewing the loan a renewal replaces, or null for a new loan
   */
  public PlannedLoan planned(MonthlyLoanRequest r, Customer customer, LoanAccount renewing) {
    Plan plan = plan(r, customer, renewing);
    Pricing p = plan.pricing();
    Map<String, Object> extra = new LinkedHashMap<>();
    if (plan.months() != null) {
      extra.put("months", plan.months());
    }
    LoanOrigination.Opening opening =
        new LoanOrigination.Opening(
            customer,
            plan.product(),
            new LoanAccount.Contract(
                LoanType.MONTHLY,
                plan.pricingModel(),
                null,
                plan.ratePercent(),
                plan.repaymentType(),
                p.principal(),
                p.interest(),
                p.totalPayable(),
                p.installmentAmount(),
                p.lastInstallmentAmount(),
                p.installmentCount(),
                null,
                plan.graceDays(),
                plan.termDays(),
                plan.disbursementDate(),
                r.disbursementMethod(),
                plan.schedule().firstDueDate(),
                plan.schedule().expectedEndDate()),
            plan.schedule(),
            Texts.cleanMultiline(r.notes()),
            plan.warnings().keySet(),
            extra);
    TermLoanPreview preview =
        new TermLoanPreview(
            CustomerBrief.of(customer),
            plan.product() == null
                ? null
                : new LoanResponse.ProductBrief(plan.product().getCode(), plan.product().getName()),
            LoanType.MONTHLY.name(),
            plan.pricingModel().name(),
            null,
            plan.repaymentType().name(),
            p.principal(),
            p.interest(),
            p.interestPercent(),
            p.totalPayable(),
            plan.ratePercent(),
            plan.months(),
            p.installmentAmount(),
            p.lastInstallmentAmount(),
            p.installmentCount(),
            plan.termDays(),
            plan.graceDays(),
            plan.disbursementDate(),
            r.disbursementMethod().name(),
            plan.schedule().firstDueDate(),
            plan.schedule().expectedEndDate(),
            plan.anchors() == null
                ? List.of()
                : TermLoanPreview.shifts(plan.anchors(), plan.schedule()),
            TermLoanPreview.warnings(plan.warnings()),
            TermLoanPreview.lines(plan.schedule()));
    return new PlannedLoan(opening, plan.warnings(), preview, PlannedLoan.NOTHING);
  }

  // ------------------------------------------------------------------ planning

  private Plan plan(MonthlyLoanRequest r, Customer customer, LoanAccount renewing) {
    LoanOrigination.requireActive(customer);
    LoanDefaults.Monthly defaults = settings.loanDefaults().monthly();
    LoanProduct product = origination.product(r.productCode(), LoanType.MONTHLY);
    List<FieldDetail> errors = new ArrayList<>();
    LocalDate disbursement =
        origination.disbursementDate(r.disbursementDate(), errors, renewing != null);

    // The product fixes the pricing model (its default rate is in that model's unit, D-52); the
    // repayment structure is the product's default and may be chosen per loan.
    PricingModel model = r.pricingModel();
    if (product != null && model != null && model != product.getPricingModel()) {
      errors.add(
          new FieldDetail(
              "pricingModel", "must be " + product.getPricingModel() + " for this product"));
    }
    if (model == null) {
      model = product != null ? product.getPricingModel() : null;
    }
    if (model == null) {
      throw ValidationFailedException.of("pricingModel", "is required");
    }
    if (model == PricingModel.FLAT_TOTAL) {
      throw ValidationFailedException.of(
          "pricingModel", "must be FIXED_TOTAL, MONTHLY_RATE, FIXED_INTEREST or CUSTOM");
    }
    RepaymentType repayment =
        r.repaymentType() != null
            ? r.repaymentType()
            : model == PricingModel.CUSTOM
                ? RepaymentType.INSTALLMENTS
                : product != null ? product.getRepaymentType() : RepaymentType.BULLET;
    if (model == PricingModel.CUSTOM && repayment == RepaymentType.BULLET) {
      errors.add(new FieldDetail("repaymentType", "a custom plan lists its installments"));
    }
    boolean bullet = repayment == RepaymentType.BULLET;

    // Values the chosen model or repayment does not use are refused, never silently ignored.
    unused(errors, "totalPayable", r.totalPayable(), model != PricingModel.FIXED_TOTAL);
    unused(errors, "ratePercent", r.ratePercent(), model != PricingModel.MONTHLY_RATE);
    unused(errors, "months", r.months(), model != PricingModel.MONTHLY_RATE);
    unused(errors, "interestAmount", r.interestAmount(), model != PricingModel.FIXED_INTEREST);
    unused(errors, "installments", r.installments(), model != PricingModel.CUSTOM);
    unused(errors, "termDays", r.termDays(), !bullet);
    unused(
        errors, "installmentCount", r.installmentCount(), bullet || model == PricingModel.CUSTOM);
    unused(errors, "firstDueDate", r.firstDueDate(), bullet || model == PricingModel.CUSTOM);

    BigDecimal rate = null;
    if (model == PricingModel.MONTHLY_RATE) {
      rate =
          r.ratePercent() != null
              ? r.ratePercent()
              : product == null ? null : product.getDefaultRatePercent();
      required(errors, "ratePercent", rate);
      required(errors, "months", r.months());
    }
    if (model == PricingModel.FIXED_TOTAL) {
      required(errors, "totalPayable", r.totalPayable());
    }
    if (model == PricingModel.FIXED_INTEREST) {
      required(errors, "interestAmount", r.interestAmount());
    }
    if (model == PricingModel.CUSTOM && (r.installments() == null || r.installments().isEmpty())) {
      errors.add(new FieldDetail("installments", "add at least one installment"));
    }

    Integer termDays = null;
    Integer count = null;
    if (bullet) {
      termDays =
          r.termDays() != null
              ? r.termDays()
              : product != null && product.getDefaultTermDays() != null
                  ? product.getDefaultTermDays()
                  : defaults.bulletTermDays();
      count = 1;
    } else if (model == PricingModel.CUSTOM) {
      count = r.installments() == null ? null : r.installments().size();
    } else {
      count =
          r.installmentCount() != null
              ? r.installmentCount()
              : model == PricingModel.MONTHLY_RATE && r.months() != null
                  ? r.months()
                  : product == null ? null : product.getDefaultInstallmentCount();
      required(errors, "installmentCount", count);
      required(errors, "firstDueDate", r.firstDueDate());
      if (r.firstDueDate() != null && r.firstDueDate().isBefore(disbursement)) {
        errors.add(new FieldDetail("firstDueDate", "must not be before the disbursement date"));
      }
    }
    if (model == PricingModel.CUSTOM
        && r.installments() != null
        && !r.installments().isEmpty()
        && r.installments().get(0).dueDate().isBefore(disbursement)) {
      errors.add(
          new FieldDetail("installments[0].dueDate", "must not be before the disbursement date"));
    }
    if (!errors.isEmpty()) {
      throw new ValidationFailedException(errors);
    }

    Pricing pricing;
    Schedule schedule;
    List<LocalDate> anchors;
    try {
      pricing =
          switch (model) {
            case FIXED_TOTAL ->
                PricingCalculator.fixedTotal(r.principal(), r.totalPayable(), count);
            case MONTHLY_RATE ->
                PricingCalculator.monthlyRate(r.principal(), rate, r.months(), count);
            case FIXED_INTEREST ->
                PricingCalculator.fixedInterest(r.principal(), r.interestAmount(), count);
            case CUSTOM ->
                PricingCalculator.custom(
                    r.principal(),
                    r.installments().stream()
                        .map(MonthlyLoanRequest.CustomInstallment::amount)
                        .toList());
            case FLAT_TOTAL -> throw new IllegalStateException("checked above");
          };
      List<LocalDate> dates;
      if (model == PricingModel.CUSTOM) {
        dates =
            ScheduleDates.custom(
                r.installments().stream()
                    .map(MonthlyLoanRequest.CustomInstallment::dueDate)
                    .toList());
        anchors = null;
      } else if (bullet) {
        Set<LocalDate> off = holidays.datesFrom(disbursement);
        dates = List.of(ScheduleDates.bullet(disbursement, termDays, off));
        anchors = List.of(disbursement.plusDays(termDays));
      } else {
        dates =
            ScheduleDates.monthly(r.firstDueDate(), count, holidays.datesFrom(r.firstDueDate()));
        anchors = ScheduleDates.monthlyAnchors(r.firstDueDate(), count);
      }
      schedule = Schedule.of(pricing, dates);
    } catch (IllegalTermsException e) {
      throw ValidationFailedException.of(e.field(), e.getMessage());
    }
    LoanOrigination.checkProductLimits(product, pricing, valueField(model));
    int grace = product != null ? product.getGraceDays() : defaults.graceDays();
    String noun = bullet ? "repayment" : "monthly installment";
    return new Plan(
        customer,
        product,
        model,
        repayment,
        pricing,
        rate,
        model == PricingModel.MONTHLY_RATE ? r.months() : null,
        termDays,
        schedule,
        anchors,
        grace,
        disbursement,
        origination.commonWarnings(
            pricing,
            disbursement,
            customer.getId(),
            noun,
            renewing == null ? null : renewing.getId()));
  }

  private static void unused(List<FieldDetail> errors, String field, Object value, boolean unused) {
    if (unused && value != null) {
      errors.add(new FieldDetail(field, "is not used with these terms"));
    }
  }

  private static void required(List<FieldDetail> errors, String field, Object value) {
    if (value == null) {
      errors.add(new FieldDetail(field, "is required"));
    }
  }

  private static String valueField(PricingModel model) {
    return switch (model) {
      case FIXED_TOTAL -> "totalPayable";
      case MONTHLY_RATE -> "ratePercent";
      case FIXED_INTEREST -> "interestAmount";
      case CUSTOM, FLAT_TOTAL -> "installments";
    };
  }
}
