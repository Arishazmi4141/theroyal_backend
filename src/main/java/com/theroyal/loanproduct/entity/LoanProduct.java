package com.theroyal.loanproduct.entity;

import com.theroyal.loan.calculation.CollectionDays;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.calculation.PricingModel;
import com.theroyal.loan.calculation.RepaymentType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

/**
 * A loan template that prefills the loan wizard. Loans copy every term at creation, so changing a
 * product never changes an existing loan. Code and loan type are fixed once created.
 */
@Entity
@Table(name = "loan_products")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LoanProduct {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "public_id", nullable = false, unique = true, updatable = false)
  private UUID publicId;

  @Column(nullable = false, unique = true, length = 30, updatable = false)
  private String code;

  @Column(nullable = false, length = 80)
  private String name;

  @Column(length = 300)
  private String description;

  @Enumerated(EnumType.STRING)
  @Column(name = "loan_type", nullable = false, length = 30, updatable = false)
  private LoanType loanType;

  @Enumerated(EnumType.STRING)
  @Column(name = "pricing_model", nullable = false, length = 30)
  private PricingModel pricingModel;

  @Enumerated(EnumType.STRING)
  @Column(name = "repayment_type", nullable = false, length = 30)
  private RepaymentType repaymentType;

  @Column(name = "default_installment_count")
  private Integer defaultInstallmentCount;

  @Column(name = "default_rate_percent", precision = 9, scale = 4)
  private BigDecimal defaultRatePercent;

  @Column(name = "max_interest_percent", precision = 9, scale = 4)
  private BigDecimal maxInterestPercent;

  @Column(name = "default_term_days")
  private Integer defaultTermDays;

  @Column(name = "collection_days", length = 27)
  private String collectionDays;

  @Column(name = "grace_days", nullable = false)
  private int graceDays;

  @Column(name = "min_principal", precision = 14, scale = 2)
  private BigDecimal minPrincipal;

  @Column(name = "max_principal", precision = 14, scale = 2)
  private BigDecimal maxPrincipal;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 30)
  private ProductStatus status;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "created_by", updatable = false)
  private Long createdBy;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "updated_by")
  private Long updatedBy;

  @Version
  @Column(nullable = false)
  private long version;

  /** The editable terms, already validated and normalised by the service. */
  public record Terms(
      String name,
      String description,
      PricingModel pricingModel,
      RepaymentType repaymentType,
      Integer defaultInstallmentCount,
      BigDecimal defaultRatePercent,
      BigDecimal maxInterestPercent,
      Integer defaultTermDays,
      Set<DayOfWeek> collectionDays,
      int graceDays,
      BigDecimal minPrincipal,
      BigDecimal maxPrincipal) {}

  public static LoanProduct create(String code, LoanType loanType, Terms terms, Long actorId) {
    LoanProduct p = new LoanProduct();
    p.publicId = UUID.randomUUID();
    p.code = Objects.requireNonNull(code);
    p.loanType = Objects.requireNonNull(loanType);
    p.status = ProductStatus.ACTIVE;
    p.createdBy = actorId;
    p.apply(terms, actorId);
    return p;
  }

  public void update(Terms terms, Long actorId) {
    apply(terms, actorId);
  }

  public void changeStatus(ProductStatus newStatus, Long actorId) {
    status = Objects.requireNonNull(newStatus);
    updatedBy = actorId;
  }

  public boolean isActive() {
    return status == ProductStatus.ACTIVE;
  }

  public Set<DayOfWeek> collectionDaySet() {
    return CollectionDays.parse(collectionDays);
  }

  public Map<String, Object> snapshot() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("code", code);
    m.put("name", name);
    m.put("description", description);
    m.put("loanType", loanType.name());
    m.put("pricingModel", pricingModel.name());
    m.put("repaymentType", repaymentType.name());
    m.put("defaultInstallmentCount", defaultInstallmentCount);
    m.put("defaultRatePercent", plain(defaultRatePercent));
    m.put("maxInterestPercent", plain(maxInterestPercent));
    m.put("defaultTermDays", defaultTermDays);
    m.put("collectionDays", collectionDays);
    m.put("graceDays", graceDays);
    m.put("minPrincipal", plain(minPrincipal));
    m.put("maxPrincipal", plain(maxPrincipal));
    m.put("status", status.name());
    return m;
  }

  private void apply(Terms t, Long actorId) {
    this.name = Objects.requireNonNull(t.name());
    this.description = t.description();
    this.pricingModel = Objects.requireNonNull(t.pricingModel());
    this.repaymentType = Objects.requireNonNull(t.repaymentType());
    this.defaultInstallmentCount = t.defaultInstallmentCount();
    this.defaultRatePercent = t.defaultRatePercent();
    this.maxInterestPercent = t.maxInterestPercent();
    this.defaultTermDays = t.defaultTermDays();
    this.collectionDays =
        t.collectionDays() == null ? null : CollectionDays.format(t.collectionDays());
    this.graceDays = t.graceDays();
    this.minPrincipal = t.minPrincipal();
    this.maxPrincipal = t.maxPrincipal();
    this.updatedBy = actorId;
  }

  private static String plain(BigDecimal value) {
    return value == null ? null : value.toPlainString();
  }
}
