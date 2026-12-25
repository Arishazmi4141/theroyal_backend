package com.theroyal.collection.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.DynamicUpdate;

/**
 * A collection (spec §5). Append-only: the only change ever made is {@link #markReversed()}, which
 * the database also enforces (trigger {@code payments_guard_update}).
 */
@Entity
@Table(name = "payments")
@Getter
@DynamicUpdate
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Payment {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "public_id", nullable = false, updatable = false)
  private UUID publicId;

  @Column(name = "receipt_number", nullable = false, updatable = false, length = 20)
  private String receiptNumber;

  @Column(name = "loan_id", nullable = false, updatable = false)
  private Long loanId;

  @Column(name = "customer_id", nullable = false, updatable = false)
  private Long customerId;

  @Column(name = "collected_by_user_id", nullable = false, updatable = false)
  private Long collectedByUserId;

  @Column(name = "collector_employee_id", updatable = false)
  private Long collectorEmployeeId;

  @Column(name = "payment_date", nullable = false, updatable = false)
  private LocalDate paymentDate;

  @Column(name = "posted_at", nullable = false, updatable = false)
  private Instant postedAt;

  @Column(nullable = false, updatable = false, precision = 14, scale = 2)
  private BigDecimal amount;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, updatable = false, length = 20)
  private PaymentMethod method;

  @Column(name = "reference_no", updatable = false, length = 60)
  private String referenceNo;

  @Column(updatable = false, length = 500)
  private String notes;

  @Column(
      name = "principal_portion",
      nullable = false,
      updatable = false,
      precision = 14,
      scale = 2)
  private BigDecimal principalPortion;

  @Column(name = "interest_portion", nullable = false, updatable = false, precision = 14, scale = 2)
  private BigDecimal interestPortion;

  @Column(name = "cash_account_id", nullable = false, updatable = false)
  private Long cashAccountId;

  @Column(
      name = "outstanding_after",
      nullable = false,
      updatable = false,
      precision = 14,
      scale = 2)
  private BigDecimal outstandingAfter;

  @Column(name = "is_backdated", nullable = false, updatable = false)
  private boolean backdated;

  @Column(name = "backdate_reason", updatable = false, length = 300)
  private String backdateReason;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private PaymentStatus status;

  /** Everything about a new payment except its id. */
  public record Draft(
      String receiptNumber,
      Long loanId,
      Long customerId,
      Long collectedByUserId,
      Long collectorEmployeeId,
      LocalDate paymentDate,
      Instant postedAt,
      BigDecimal amount,
      PaymentMethod method,
      String referenceNo,
      String notes,
      BigDecimal principalPortion,
      BigDecimal interestPortion,
      Long cashAccountId,
      BigDecimal outstandingAfter,
      String backdateReason) {}

  public static Payment post(Draft d) {
    Payment p = new Payment();
    p.publicId = UUID.randomUUID();
    p.receiptNumber = d.receiptNumber();
    p.loanId = d.loanId();
    p.customerId = d.customerId();
    p.collectedByUserId = d.collectedByUserId();
    p.collectorEmployeeId = d.collectorEmployeeId();
    p.paymentDate = d.paymentDate();
    p.postedAt = d.postedAt();
    p.amount = d.amount();
    p.method = d.method();
    p.referenceNo = d.referenceNo();
    p.notes = d.notes();
    p.principalPortion = d.principalPortion();
    p.interestPortion = d.interestPortion();
    p.cashAccountId = d.cashAccountId();
    p.outstandingAfter = d.outstandingAfter();
    p.backdated = d.backdateReason() != null;
    p.backdateReason = d.backdateReason();
    p.status = PaymentStatus.POSTED;
    return p;
  }

  public boolean isPosted() {
    return status == PaymentStatus.POSTED;
  }

  public void markReversed() {
    if (status != PaymentStatus.POSTED) {
      throw new IllegalStateException("payment is already reversed");
    }
    this.status = PaymentStatus.REVERSED;
  }
}
