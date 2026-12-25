package com.theroyal.loan.entity;

import com.theroyal.loan.calculation.InstallmentStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * A scheduled installment. Rows are inserted in bulk by {@code InstallmentWriter}; the allocated
 * amount changes only together with payment allocations, the waived amount only together with a
 * waiver adjustment (V8). The expected amount never changes: it is the history of the contract.
 */
@Entity
@Table(name = "loan_installments")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Installment {

  @Id private Long id;

  @Column(name = "loan_id", nullable = false, updatable = false)
  private Long loanId;

  @Column(name = "schedule_version_id", nullable = false, updatable = false)
  private Long scheduleVersionId;

  @Column(nullable = false, updatable = false)
  private int seq;

  @Column(name = "due_date", nullable = false, updatable = false)
  private LocalDate dueDate;

  @Column(name = "expected_amount", nullable = false, precision = 14, scale = 2)
  private BigDecimal expectedAmount;

  @Column(name = "allocated_amount", nullable = false, precision = 14, scale = 2)
  private BigDecimal allocatedAmount;

  @Column(name = "waived_amount", nullable = false, precision = 14, scale = 2)
  private BigDecimal waivedAmount;

  @Column(name = "settled_on")
  private LocalDate settledOn;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 30)
  private InstallmentStatus status;

  @Column(name = "superseded_by_version_id")
  private Long supersededByVersionId;

  @Column(name = "adjustment_reason", length = 300)
  private String adjustmentReason;

  public boolean isSuperseded() {
    return supersededByVersionId != null;
  }

  /** What the customer owes for this installment: expected less any waiver. */
  public BigDecimal payable() {
    return expectedAmount.subtract(waivedAmount);
  }

  public BigDecimal remaining() {
    return payable().subtract(allocatedAmount);
  }

  /**
   * Adds money from a payment made on {@code paymentDate}. The matching {@code payment_allocations}
   * row is written by the caller; the database checks both agree at commit.
   */
  public void allocate(BigDecimal amount, LocalDate paymentDate) {
    BigDecimal after = allocatedAmount.add(amount);
    if (amount.signum() <= 0 || after.compareTo(payable()) > 0) {
      throw new IllegalArgumentException("allocation outside the installment's open amount");
    }
    this.allocatedAmount = after;
    if (after.compareTo(payable()) == 0) {
      this.settledOn = paymentDate;
    }
  }

  /** Gives back money of a reversed payment; the installment is open again. */
  public void release(BigDecimal amount) {
    BigDecimal after = allocatedAmount.subtract(amount);
    if (amount.signum() <= 0 || after.signum() < 0) {
      throw new IllegalArgumentException("release larger than the allocated amount");
    }
    this.allocatedAmount = after;
    this.settledOn = null;
  }

  /**
   * Waives part of what is still open (spec §10, §11). The caller records the adjustment and the
   * loan's {@code interest_waived}; the database checks the three agree at commit.
   */
  public void waive(BigDecimal amount, String reason, LocalDate on) {
    if (amount.signum() <= 0 || amount.compareTo(remaining()) > 0) {
      throw new IllegalArgumentException("waiver outside the installment's open amount");
    }
    this.waivedAmount = waivedAmount.add(amount);
    this.adjustmentReason = reason;
    if (remaining().signum() == 0) {
      this.settledOn = on;
    }
  }

  /** Replaced by a newer schedule segment (top-up); its allocations stay as they are. */
  public void supersede(long versionId) {
    if (supersededByVersionId != null) {
      throw new IllegalStateException("installment already superseded");
    }
    this.supersededByVersionId = versionId;
    this.status = InstallmentStatus.SUPERSEDED;
  }

  /** Refreshes the stored status, a cache of {@code InstallmentStatusRules} for lists. */
  public void cacheStatus(InstallmentStatus status) {
    this.status = status;
  }
}
