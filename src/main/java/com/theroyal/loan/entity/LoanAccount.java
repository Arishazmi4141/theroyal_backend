package com.theroyal.loan.entity;

import com.theroyal.loan.calculation.CollectionDays;
import com.theroyal.loan.calculation.DelinquencyState;
import com.theroyal.loan.calculation.LoanPosition;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.calculation.PricingCalculator.FlatInputMode;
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
import java.time.LocalDate;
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
 * A loan of any type (D-02). The contract fields never change after creation except through a new
 * schedule version or a top-up; balances are a cache of installments, allocations and the ledger.
 */
@Entity
@Table(name = "loan_accounts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LoanAccount {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "public_id", nullable = false, unique = true, updatable = false)
  private UUID publicId;

  @Column(name = "loan_number", nullable = false, unique = true, length = 20, updatable = false)
  private String loanNumber;

  @Column(name = "customer_id", nullable = false, updatable = false)
  private Long customerId;

  @Column(name = "product_id", updatable = false)
  private Long productId;

  @Enumerated(EnumType.STRING)
  @Column(name = "loan_type", nullable = false, length = 30, updatable = false)
  private LoanType loanType;

  @Enumerated(EnumType.STRING)
  @Column(name = "pricing_model", nullable = false, length = 30, updatable = false)
  private PricingModel pricingModel;

  @Enumerated(EnumType.STRING)
  @Column(name = "input_mode", length = 20, updatable = false)
  private FlatInputMode inputMode;

  @Column(name = "rate_percent", precision = 9, scale = 4, updatable = false)
  private BigDecimal ratePercent;

  @Enumerated(EnumType.STRING)
  @Column(name = "repayment_type", nullable = false, length = 30, updatable = false)
  private RepaymentType repaymentType;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 30)
  private LoanStatus status;

  @Column(
      name = "original_principal",
      nullable = false,
      precision = 14,
      scale = 2,
      updatable = false)
  private BigDecimal originalPrincipal;

  @Column(name = "topup_principal_total", nullable = false, precision = 14, scale = 2)
  private BigDecimal topupPrincipalTotal;

  @Column(name = "contract_interest_total", nullable = false, precision = 14, scale = 2)
  private BigDecimal contractInterestTotal;

  @Column(name = "total_payable", nullable = false, precision = 14, scale = 2)
  private BigDecimal totalPayable;

  @Column(name = "installment_amount", nullable = false, precision = 14, scale = 2)
  private BigDecimal installmentAmount;

  @Column(name = "last_installment_amount", nullable = false, precision = 14, scale = 2)
  private BigDecimal lastInstallmentAmount;

  @Column(name = "installment_count", nullable = false)
  private int installmentCount;

  @Column(name = "collection_days", length = 27)
  private String collectionDays;

  @Column(name = "grace_days", nullable = false)
  private int graceDays;

  @Column(name = "term_days")
  private Integer termDays;

  @Column(name = "disbursement_date", nullable = false, updatable = false)
  private LocalDate disbursementDate;

  @Enumerated(EnumType.STRING)
  @Column(name = "disbursement_method", nullable = false, length = 20, updatable = false)
  private DisbursementMethod disbursementMethod;

  @Column(name = "first_due_date", nullable = false)
  private LocalDate firstDueDate;

  @Column(name = "expected_end_date", nullable = false)
  private LocalDate expectedEndDate;

  @Column(name = "total_collected", nullable = false, precision = 14, scale = 2)
  private BigDecimal totalCollected;

  @Column(name = "principal_recovered", nullable = false, precision = 14, scale = 2)
  private BigDecimal principalRecovered;

  @Column(name = "interest_recognized", nullable = false, precision = 14, scale = 2)
  private BigDecimal interestRecognized;

  @Column(name = "interest_waived", nullable = false, precision = 14, scale = 2)
  private BigDecimal interestWaived;

  @Column(name = "principal_written_off", nullable = false, precision = 14, scale = 2)
  private BigDecimal principalWrittenOff;

  @Column(name = "total_outstanding", nullable = false, precision = 14, scale = 2)
  private BigDecimal totalOutstanding;

  @Column(name = "arrears_amount", nullable = false, precision = 14, scale = 2)
  private BigDecimal arrearsAmount;

  @Column(name = "days_past_due", nullable = false)
  private int daysPastDue;

  @Enumerated(EnumType.STRING)
  @Column(name = "delinquency_state", nullable = false, length = 30)
  private DelinquencyState delinquencyState;

  @Column(name = "projected_completion_date")
  private LocalDate projectedCompletionDate;

  @Column(name = "balances_as_of", nullable = false)
  private LocalDate balancesAsOf;

  @Column(name = "last_payment_date")
  private LocalDate lastPaymentDate;

  @Column(name = "ready_to_close", nullable = false)
  private boolean readyToClose;

  @Column(name = "closed_at")
  private Instant closedAt;

  @Column(name = "closed_by")
  private Long closedBy;

  @Column(name = "closure_note", length = 500)
  private String closureNote;

  @Column(name = "written_off_at")
  private Instant writtenOffAt;

  @Column(name = "written_off_by")
  private Long writtenOffBy;

  @Column(name = "cancel_reason", length = 500)
  private String cancelReason;

  @Column(name = "cancelled_at")
  private Instant cancelledAt;

  @Column(name = "cancelled_by")
  private Long cancelledBy;

  @Column(length = 2000)
  private String notes;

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

  /** The agreed terms of a new loan, already validated and priced. */
  public record Contract(
      LoanType loanType,
      PricingModel pricingModel,
      FlatInputMode inputMode,
      BigDecimal ratePercent,
      RepaymentType repaymentType,
      BigDecimal principal,
      BigDecimal interest,
      BigDecimal totalPayable,
      BigDecimal installmentAmount,
      BigDecimal lastInstallmentAmount,
      int installmentCount,
      Set<DayOfWeek> collectionDays,
      int graceDays,
      Integer termDays,
      LocalDate disbursementDate,
      DisbursementMethod disbursementMethod,
      LocalDate firstDueDate,
      LocalDate expectedEndDate) {}

  /** A disbursed (ACTIVE) loan with nothing collected yet. */
  public static LoanAccount open(
      String loanNumber,
      Long customerId,
      Long productId,
      Contract c,
      String notes,
      LocalDate today,
      Long actorId) {
    LoanAccount l = new LoanAccount();
    l.publicId = UUID.randomUUID();
    l.loanNumber = Objects.requireNonNull(loanNumber);
    l.customerId = Objects.requireNonNull(customerId);
    l.productId = productId;
    l.loanType = c.loanType();
    l.pricingModel = c.pricingModel();
    l.inputMode = c.inputMode();
    l.ratePercent = c.ratePercent();
    l.repaymentType = c.repaymentType();
    l.status = LoanStatus.ACTIVE;
    l.originalPrincipal = c.principal();
    l.topupPrincipalTotal = zero();
    l.contractInterestTotal = c.interest();
    l.totalPayable = c.totalPayable();
    l.installmentAmount = c.installmentAmount();
    l.lastInstallmentAmount = c.lastInstallmentAmount();
    l.installmentCount = c.installmentCount();
    l.collectionDays =
        c.collectionDays() == null ? null : CollectionDays.format(c.collectionDays());
    l.graceDays = c.graceDays();
    l.termDays = c.termDays();
    l.disbursementDate = c.disbursementDate();
    l.disbursementMethod = c.disbursementMethod();
    l.firstDueDate = c.firstDueDate();
    l.expectedEndDate = c.expectedEndDate();
    l.totalCollected = zero();
    l.principalRecovered = zero();
    l.interestRecognized = zero();
    l.interestWaived = zero();
    l.principalWrittenOff = zero();
    l.totalOutstanding = c.totalPayable();
    l.arrearsAmount = zero();
    l.daysPastDue = 0;
    l.delinquencyState = DelinquencyState.CURRENT;
    l.projectedCompletionDate = c.expectedEndDate();
    l.balancesAsOf = today;
    l.notes = notes;
    l.createdBy = actorId;
    l.updatedBy = actorId;
    return l;
  }

  /** {@code P}: original principal plus top-ups. */
  public BigDecimal totalPrincipal() {
    return originalPrincipal.add(topupPrincipalTotal);
  }

  public Set<DayOfWeek> collectionDaySet() {
    return CollectionDays.parse(collectionDays);
  }

  /**
   * Books a collection of {@code amount} split principal-first (spec §5.2). The caller has checked
   * that the loan is active and the amount does not exceed the outstanding balance.
   */
  public void applyCollection(
      BigDecimal amount,
      BigDecimal principalDelta,
      BigDecimal interestDelta,
      LocalDate paymentDate,
      Long actorId) {
    if (principalDelta.add(interestDelta).compareTo(amount) != 0) {
      throw new IllegalArgumentException("split does not add up to the amount");
    }
    this.totalCollected = totalCollected.add(amount);
    this.principalRecovered = principalRecovered.add(principalDelta);
    this.interestRecognized = interestRecognized.add(interestDelta);
    this.totalOutstanding = totalOutstanding.subtract(amount);
    if (totalOutstanding.signum() < 0) {
      throw new IllegalStateException("collection exceeds the outstanding balance");
    }
    if (lastPaymentDate == null || paymentDate.isAfter(lastPaymentDate)) {
      this.lastPaymentDate = paymentDate;
    }
    this.readyToClose = totalOutstanding.signum() == 0;
    this.updatedBy = actorId;
  }

  /**
   * Undoes a collection (spec §13). Deltas are the signed (≤ 0) principal-first deltas of the
   * reversal; {@code lastPaymentDate} is the latest remaining posted payment, if any.
   */
  public void applyReversal(
      BigDecimal amount,
      BigDecimal principalDelta,
      BigDecimal interestDelta,
      LocalDate lastPaymentDate,
      Long actorId) {
    if (principalDelta.add(interestDelta).negate().compareTo(amount) != 0) {
      throw new IllegalArgumentException("split does not add up to the amount");
    }
    this.totalCollected = totalCollected.subtract(amount);
    this.principalRecovered = principalRecovered.add(principalDelta);
    this.interestRecognized = interestRecognized.add(interestDelta);
    this.totalOutstanding = totalOutstanding.add(amount);
    this.lastPaymentDate = lastPaymentDate;
    this.readyToClose = false;
    this.updatedBy = actorId;
  }

  /**
   * Books a disbursed top-up (spec §8): principal and contract interest grow, the regular
   * installment, installment count and contract end follow the new schedule segment. The original
   * principal never changes.
   *
   * @param installmentCount installments of the current schedule (kept + new segment)
   */
  public void applyTopUp(
      BigDecimal amount,
      BigDecimal interest,
      BigDecimal newInstallmentAmount,
      BigDecimal newLastInstallmentAmount,
      int installmentCount,
      LocalDate newExpectedEndDate,
      Long actorId) {
    requireStatus(LoanStatus.ACTIVE);
    if (amount.signum() <= 0 || interest.signum() < 0) {
      throw new IllegalArgumentException("top-up amount must be > 0 and interest ≥ 0");
    }
    BigDecimal added = amount.add(interest);
    this.topupPrincipalTotal = topupPrincipalTotal.add(amount);
    this.contractInterestTotal = contractInterestTotal.add(interest);
    this.totalPayable = totalPayable.add(added);
    this.totalOutstanding = totalOutstanding.add(added);
    this.installmentAmount = newInstallmentAmount;
    this.lastInstallmentAmount = newLastInstallmentAmount;
    this.installmentCount = installmentCount;
    this.expectedEndDate = newExpectedEndDate;
    this.readyToClose = false;
    this.updatedBy = actorId;
  }

  /**
   * A new schedule segment without new money (reschedule or holiday reschedule, spec §9): only the
   * schedule terms change, never what is owed.
   */
  public void reschedule(
      BigDecimal newInstallmentAmount,
      BigDecimal newLastInstallmentAmount,
      int installmentCount,
      LocalDate newExpectedEndDate,
      Long actorId) {
    requireStatus(LoanStatus.ACTIVE);
    this.installmentAmount = newInstallmentAmount;
    this.lastInstallmentAmount = newLastInstallmentAmount;
    this.installmentCount = installmentCount;
    this.expectedEndDate = newExpectedEndDate;
    this.updatedBy = actorId;
  }

  /** Waives contract interest still owed (memo only: interest is recognised on cash, D-17). */
  public void waiveInterest(BigDecimal amount, Long actorId) {
    requireStatus(LoanStatus.ACTIVE);
    BigDecimal open = contractInterestTotal.subtract(interestRecognized).subtract(interestWaived);
    if (amount.signum() <= 0 || amount.compareTo(open) > 0) {
      throw new IllegalArgumentException("waiver outside the interest still owed");
    }
    this.interestWaived = interestWaived.add(amount);
    this.totalOutstanding = totalOutstanding.subtract(amount);
    this.readyToClose = totalOutstanding.signum() == 0;
    this.updatedBy = actorId;
  }

  /**
   * Closed through a renewal (CLAUDE.md §5.2): only with nothing left to pay. A CLOSED loan that is
   * renewed later keeps its status; the renewal record links the two.
   */
  public void markRenewed(String newLoanNumber, Instant at, Long actorId) {
    requireStatus(LoanStatus.ACTIVE);
    if (totalOutstanding.signum() != 0) {
      throw new IllegalStateException("a loan with an outstanding balance cannot be renewed");
    }
    this.status = LoanStatus.RENEWED;
    this.readyToClose = false;
    this.closedAt = at;
    this.closedBy = actorId;
    this.closureNote = "Renewed into " + newLoanNumber;
    this.updatedBy = actorId;
  }

  /**
   * Closes a fully paid loan (spec §11): only ACTIVE with nothing left to pay. Never automatic: the
   * admin confirms (Q-40).
   */
  public void close(String note, Instant at, Long actorId) {
    requireStatus(LoanStatus.ACTIVE);
    if (totalOutstanding.signum() != 0) {
      throw new IllegalStateException("a loan with an outstanding balance cannot be closed");
    }
    this.status = LoanStatus.CLOSED;
    this.readyToClose = false;
    this.closedAt = at;
    this.closedBy = actorId;
    this.closureNote = note;
    this.updatedBy = actorId;
  }

  /**
   * Writes the loan off (spec §12): the principal still owed becomes a bad debt and the contract
   * interest still owed is waived (memo), so nothing is left to pay. The caller has spread the
   * interest over the installments and recorded both adjustments.
   */
  public void writeOff(BigDecimal principal, BigDecimal interest, Instant at, Long actorId) {
    requireStatus(LoanStatus.ACTIVE);
    BigDecimal principalOpen =
        totalPrincipal().subtract(principalRecovered).subtract(principalWrittenOff);
    BigDecimal interestOpen =
        contractInterestTotal.subtract(interestRecognized).subtract(interestWaived);
    if (principal.compareTo(principalOpen) != 0 || interest.compareTo(interestOpen) != 0) {
      throw new IllegalArgumentException("a write-off takes exactly what is still owed");
    }
    this.principalWrittenOff = principalWrittenOff.add(principal);
    this.interestWaived = interestWaived.add(interest);
    this.totalOutstanding = totalOutstanding.subtract(principal).subtract(interest);
    if (totalOutstanding.signum() != 0) {
      throw new IllegalStateException("balance not zero after the write-off");
    }
    this.status = LoanStatus.WRITTEN_OFF;
    this.readyToClose = false;
    this.writtenOffAt = at;
    this.writtenOffBy = actorId;
    this.updatedBy = actorId;
  }

  /**
   * Cancels a loan entered by mistake (OD-7): only while nothing at all has happened on it. The
   * caller has checked that and reversed the disbursement; the loan then owes nothing (V14) and
   * keeps its schedule as history.
   */
  public void cancel(String reason, Instant at, Long actorId) {
    requireStatus(LoanStatus.ACTIVE);
    if (totalCollected.signum() != 0
        || interestWaived.signum() != 0
        || principalWrittenOff.signum() != 0
        || topupPrincipalTotal.signum() != 0) {
      throw new IllegalStateException("only an untouched loan can be cancelled");
    }
    this.status = LoanStatus.CANCELLED;
    this.totalOutstanding = zero();
    this.arrearsAmount = zero();
    this.daysPastDue = 0;
    this.delinquencyState = DelinquencyState.CURRENT;
    this.readyToClose = false;
    this.cancelReason = Objects.requireNonNull(reason);
    this.cancelledAt = at;
    this.cancelledBy = actorId;
    this.updatedBy = actorId;
  }

  private void requireStatus(LoanStatus expected) {
    if (status != expected) {
      throw new IllegalStateException("loan " + loanNumber + " is " + status);
    }
  }

  /** Copies the date-dependent figures of a freshly computed position into the cache. */
  public void cachePosition(LoanPosition p) {
    this.arrearsAmount = p.arrears();
    this.daysPastDue = p.daysPastDue();
    this.delinquencyState = p.delinquency();
    this.projectedCompletionDate = p.projectedCompletionDate();
    this.balancesAsOf = p.asOf();
  }

  public Map<String, Object> snapshot() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("loanNumber", loanNumber);
    m.put("loanType", loanType.name());
    m.put("status", status.name());
    m.put("pricingModel", pricingModel.name());
    m.put("inputMode", inputMode == null ? null : inputMode.name());
    m.put("ratePercent", plain(ratePercent));
    m.put("principal", plain(originalPrincipal));
    m.put("interest", plain(contractInterestTotal));
    m.put("totalPayable", plain(totalPayable));
    m.put("installmentAmount", plain(installmentAmount));
    m.put("lastInstallmentAmount", plain(lastInstallmentAmount));
    m.put("installmentCount", installmentCount);
    m.put("collectionDays", collectionDays);
    m.put("graceDays", graceDays);
    m.put("disbursementDate", disbursementDate.toString());
    m.put("disbursementMethod", disbursementMethod.name());
    m.put("firstDueDate", firstDueDate.toString());
    m.put("expectedEndDate", expectedEndDate.toString());
    return m;
  }

  private static String plain(BigDecimal v) {
    return v == null ? null : v.toPlainString();
  }

  private static BigDecimal zero() {
    return BigDecimal.ZERO.setScale(2);
  }
}
