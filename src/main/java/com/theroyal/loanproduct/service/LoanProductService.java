package com.theroyal.loanproduct.service;

import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.audit.service.Changes;
import com.theroyal.common.api.ApiErrorResponse.FieldDetail;
import com.theroyal.common.error.ConflictException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.text.Texts;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.calculation.PricingModel;
import com.theroyal.loan.calculation.RepaymentType;
import com.theroyal.loanproduct.dto.CreateLoanProductRequest;
import com.theroyal.loanproduct.dto.LoanProductResponse;
import com.theroyal.loanproduct.dto.UpdateLoanProductRequest;
import com.theroyal.loanproduct.entity.LoanProduct;
import com.theroyal.loanproduct.entity.ProductStatus;
import com.theroyal.loanproduct.repository.LoanProductRepository;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.settings.service.SettingsService;
import com.theroyal.settings.value.LoanDefaults;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DayOfWeek;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.data.domain.Sort;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Loan products (A-29 tab 2). The service checks every rule the database also enforces, so the
 * admin gets a field-level message instead of a generic conflict.
 */
@Service
public class LoanProductService {

  private static final Pattern CODE = Pattern.compile("^[A-Z0-9][A-Z0-9-]{1,29}$");
  private static final String ENTITY = "LOAN_PRODUCT";

  private final LoanProductRepository products;
  private final SettingsService settings;
  private final AuditService audit;

  public LoanProductService(
      LoanProductRepository products, SettingsService settings, AuditService audit) {
    this.products = products;
    this.settings = settings;
    this.audit = audit;
  }

  /** The product fields shared by create and update, before validation. */
  private record Draft(
      String name,
      String description,
      PricingModel pricingModel,
      RepaymentType repaymentType,
      Integer defaultInstallmentCount,
      BigDecimal defaultRatePercent,
      BigDecimal maxInterestPercent,
      Integer defaultTermDays,
      List<DayOfWeek> collectionDays,
      Integer graceDays,
      BigDecimal minPrincipal,
      BigDecimal maxPrincipal) {}

  // ------------------------------------------------------------------ reads

  @Transactional(readOnly = true)
  public List<LoanProductResponse> list(LoanType type, ProductStatus status, String q) {
    Specification<LoanProduct> spec = (root, query, cb) -> cb.conjunction();
    if (type != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("loanType"), type));
    }
    if (status != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("status"), status));
    }
    String term = Texts.clean(q);
    if (term != null) {
      String like = Texts.likeContains(term.toLowerCase(Locale.ROOT));
      spec =
          spec.and((root, query, cb) ->
              cb.or(
                  cb.like(cb.lower(root.get("name")), like, '\\'),
                  cb.like(cb.lower(root.get("code")), like, '\\')));
    }
    return products.findAll(spec, Sort.by("loanType", "name", "code")).stream()
        .map(LoanProductResponse::of)
        .toList();
  }

  @Transactional(readOnly = true)
  public LoanProductResponse get(UUID publicId) {
    return LoanProductResponse.of(load(publicId));
  }

  // ------------------------------------------------------------------ writes

  @Transactional
  public LoanProductResponse create(
      CreateLoanProductRequest r, AuthenticatedUser actor, ClientInfo client) {
    String code = r.code() == null ? "" : r.code().strip().toUpperCase(Locale.ROOT);
    List<FieldDetail> errors = new ArrayList<>();
    if (!CODE.matcher(code).matches()) {
      errors.add(
          new FieldDetail("code", "use 2–30 capital letters, digits or hyphens, e.g. DAILY-120"));
    }
    LoanDefaults defaults = settings.loanDefaults();
    PricingModel pricing =
        r.pricingModel() != null
            ? r.pricingModel()
            : (r.loanType() == LoanType.MONTHLY ? null : PricingModel.FLAT_TOTAL);
    RepaymentType repayment =
        r.repaymentType() != null ? r.repaymentType() : RepaymentType.INSTALLMENTS;
    Integer termDays =
        r.defaultTermDays() == null && repayment == RepaymentType.BULLET
            ? defaults.monthly().bulletTermDays()
            : r.defaultTermDays();
    List<DayOfWeek> days =
        r.collectionDays() == null && r.loanType() == LoanType.DAILY
            ? List.copyOf(defaults.daily().collectionDays())
            : r.collectionDays();
    Integer grace = r.graceDays() != null ? r.graceDays() : defaultGrace(r.loanType(), defaults);
    Draft draft =
        new Draft(
            r.name(),
            r.description(),
            pricing,
            repayment,
            r.defaultInstallmentCount(),
            r.defaultRatePercent(),
            r.maxInterestPercent(),
            termDays,
            days,
            grace,
            r.minPrincipal(),
            r.maxPrincipal());
    LoanProduct.Terms terms = terms(r.loanType(), draft, errors);
    if (products.existsByCode(code)) {
      throw new ConflictException("PRODUCT_CODE_EXISTS", "A product with this code already exists");
    }
    LoanProduct product =
        products.saveAndFlush(LoanProduct.create(code, r.loanType(), terms, actor.userId()));
    audit.record(
        AuditEntry.of(AuditAction.LOAN_PRODUCT_CREATED)
            .actor(actor.userId(), actor.role())
            .entity(ENTITY, product.getCode())
            .after(product.snapshot())
            .client(client)
            .build());
    return LoanProductResponse.of(product);
  }

  @Transactional
  public LoanProductResponse update(
      UUID publicId, UpdateLoanProductRequest r, AuthenticatedUser actor, ClientInfo client) {
    LoanProduct product = loadForUpdate(publicId);
    if (r.version() != product.getVersion()) {
      throw new ConflictException(
          "VERSION_CONFLICT", "This product was changed by someone else. Reload and try again.");
    }
    Draft draft =
        new Draft(
            r.name(),
            r.description(),
            r.pricingModel(),
            r.repaymentType(),
            r.defaultInstallmentCount(),
            r.defaultRatePercent(),
            r.maxInterestPercent(),
            r.defaultTermDays(),
            r.collectionDays(),
            r.graceDays(),
            r.minPrincipal(),
            r.maxPrincipal());
    LoanProduct.Terms terms = terms(product.getLoanType(), draft, new ArrayList<>());
    Map<String, Object> before = product.snapshot();
    product.update(terms, actor.userId());
    products.flush();
    Changes changes = Changes.between(before, product.snapshot());
    if (!changes.isEmpty()) {
      audit.record(
          AuditEntry.of(AuditAction.LOAN_PRODUCT_UPDATED)
              .actor(actor.userId(), actor.role())
              .entity(ENTITY, product.getCode())
              .before(changes.before())
              .after(changes.after())
              .client(client)
              .build());
    }
    return LoanProductResponse.of(product);
  }

  /** Inactive products are hidden from the loan wizard; loans already made are unaffected. */
  @Transactional
  public LoanProductResponse setActive(
      UUID publicId, boolean active, AuthenticatedUser actor, ClientInfo client) {
    LoanProduct product = loadForUpdate(publicId);
    ProductStatus target = active ? ProductStatus.ACTIVE : ProductStatus.INACTIVE;
    if (product.getStatus() != target) {
      product.changeStatus(target, actor.userId());
      products.flush();
      audit.record(
          AuditEntry.of(
                  active
                      ? AuditAction.LOAN_PRODUCT_ACTIVATED
                      : AuditAction.LOAN_PRODUCT_DEACTIVATED)
              .actor(actor.userId(), actor.role())
              .entity(ENTITY, product.getCode())
              .before(
                  Map.of("status", (active ? ProductStatus.INACTIVE : ProductStatus.ACTIVE).name()))
              .after(Map.of("status", target.name()))
              .client(client)
              .build());
    }
    return LoanProductResponse.of(product);
  }

  // ------------------------------------------------------------------ rules

  /**
   * Validates and normalises a draft for {@code type}; collects every problem before failing.
   * Mirrors the CHECK constraints in V4.
   */
  private static LoanProduct.Terms terms(LoanType type, Draft d, List<FieldDetail> errors) {
    String name = Texts.clean(d.name());
    if (name == null) {
      errors.add(new FieldDetail("name", "must not be blank"));
    }
    PricingModel pricing = d.pricingModel();
    if (pricing == null) {
      errors.add(new FieldDetail("pricingModel", "is required for monthly products"));
    } else if (type != LoanType.MONTHLY && pricing != PricingModel.FLAT_TOTAL) {
      errors.add(new FieldDetail("pricingModel", "daily and weekly products use FLAT_TOTAL"));
    } else if (type == LoanType.MONTHLY && pricing == PricingModel.FLAT_TOTAL) {
      errors.add(
          new FieldDetail(
              "pricingModel",
              "monthly products use FIXED_TOTAL, MONTHLY_RATE, FIXED_INTEREST or CUSTOM"));
    }

    RepaymentType repayment =
        Objects.requireNonNullElse(d.repaymentType(), RepaymentType.INSTALLMENTS);
    Integer count = d.defaultInstallmentCount();
    Integer termDays = d.defaultTermDays();
    if (repayment == RepaymentType.BULLET) {
      if (type != LoanType.MONTHLY) {
        errors.add(
            new FieldDetail("repaymentType", "a single bullet payment is for monthly loans"));
      }
      if (pricing == PricingModel.CUSTOM) {
        errors.add(new FieldDetail("repaymentType", "a custom plan lists its own installments"));
      }
      if (termDays == null) {
        errors.add(new FieldDetail("defaultTermDays", "is required for a bullet payment"));
      }
      if (count != null && count != 1) {
        errors.add(
            new FieldDetail("defaultInstallmentCount", "a bullet payment has 1 installment"));
      }
      count = null;
    } else if (termDays != null) {
      errors.add(new FieldDetail("defaultTermDays", "is only used for a bullet payment"));
    }
    if (pricing == PricingModel.CUSTOM && count != null) {
      errors.add(
          new FieldDetail("defaultInstallmentCount", "a custom plan lists its own installments"));
    }

    BigDecimal rate = scale(d.defaultRatePercent(), 4);
    BigDecimal maxInterest = scale(d.maxInterestPercent(), 4);
    if (rate != null
        && pricing != PricingModel.FLAT_TOTAL
        && pricing != PricingModel.MONTHLY_RATE) {
      errors.add(
          new FieldDetail("defaultRatePercent", "is used only by FLAT_TOTAL and MONTHLY_RATE"));
    }
    if (pricing == PricingModel.FLAT_TOTAL
        && rate != null
        && maxInterest != null
        && rate.compareTo(maxInterest) > 0) {
      errors.add(new FieldDetail("defaultRatePercent", "is above the product's interest cap"));
    }

    Set<DayOfWeek> days = null;
    if (type == LoanType.DAILY) {
      if (d.collectionDays() == null
          || d.collectionDays().isEmpty()
          || d.collectionDays().stream().anyMatch(Objects::isNull)) {
        errors.add(new FieldDetail("collectionDays", "choose at least one collection day"));
      } else {
        days = EnumSet.copyOf(d.collectionDays());
      }
    } else if (d.collectionDays() != null) {
      errors.add(
          new FieldDetail(
              "collectionDays",
              "only daily products have collection days; weekly and monthly follow the first due"
                  + " date"));
    }

    if (d.graceDays() == null) {
      errors.add(new FieldDetail("graceDays", "is required"));
    }
    BigDecimal min = scale(d.minPrincipal(), 2);
    BigDecimal max = scale(d.maxPrincipal(), 2);
    if (min != null && max != null && min.compareTo(max) > 0) {
      errors.add(new FieldDetail("maxPrincipal", "must not be less than the minimum principal"));
    }
    if (!errors.isEmpty()) {
      throw new ValidationFailedException(errors);
    }
    return new LoanProduct.Terms(
        name,
        Texts.cleanMultiline(d.description()),
        pricing,
        repayment,
        count,
        rate,
        maxInterest,
        termDays,
        days,
        d.graceDays(),
        min,
        max);
  }

  private static Integer defaultGrace(LoanType type, LoanDefaults defaults) {
    if (type == null) {
      return null;
    }
    return switch (type) {
      case DAILY -> defaults.daily().graceDays();
      case WEEKLY -> defaults.weekly().graceDays();
      case MONTHLY -> defaults.monthly().graceDays();
    };
  }

  /** Bean validation already limited the decimals; this only fixes the scale. */
  private static BigDecimal scale(BigDecimal value, int scale) {
    return value == null ? null : value.setScale(scale, RoundingMode.UNNECESSARY);
  }

  private LoanProduct load(UUID publicId) {
    return products
        .findByPublicId(publicId)
        .orElseThrow(() -> new NotFoundException("Loan product"));
  }

  private LoanProduct loadForUpdate(UUID publicId) {
    return products
        .findByPublicIdForUpdate(publicId)
        .orElseThrow(() -> new NotFoundException("Loan product"));
  }
}
