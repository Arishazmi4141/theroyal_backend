package com.theroyal.renewal.entity;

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
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.Immutable;

/** Links a renewed loan to the loan that replaces it (spec §10; append-only). */
@Entity
@Immutable
@Table(name = "loan_renewals")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LoanRenewal {

  /** The amounts of a renewal; all zero except the new loan in settle-and-new mode. */
  public record Amounts(
      BigDecimal oldOutstanding,
      BigDecimal waived,
      BigDecimal carriedForward,
      BigDecimal netCashDisbursed) {}

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "public_id", nullable = false, updatable = false)
  private UUID publicId;

  @Column(name = "old_loan_id", nullable = false, updatable = false)
  private Long oldLoanId;

  @Column(name = "new_loan_id", nullable = false, updatable = false)
  private Long newLoanId;

  @Column(name = "renewal_date", nullable = false, updatable = false)
  private LocalDate renewalDate;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20, updatable = false)
  private RenewalMode mode;

  @Column(name = "old_outstanding", nullable = false, updatable = false)
  private BigDecimal oldOutstanding;

  @Column(name = "waived_amount", nullable = false, updatable = false)
  private BigDecimal waivedAmount;

  @Column(name = "carried_forward_amount", nullable = false, updatable = false)
  private BigDecimal carriedForwardAmount;

  @Column(name = "net_cash_disbursed", nullable = false, updatable = false)
  private BigDecimal netCashDisbursed;

  @Column(name = "settlement_payment_id", updatable = false)
  private Long settlementPaymentId;

  @Column(nullable = false, length = 300, updatable = false)
  private String reason;

  @Column(name = "created_by", nullable = false, updatable = false)
  private Long createdBy;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  public LoanRenewal(
      Long oldLoanId,
      Long newLoanId,
      LocalDate renewalDate,
      RenewalMode mode,
      Amounts amounts,
      Long settlementPaymentId,
      String reason,
      Long createdBy) {
    this.publicId = UUID.randomUUID();
    this.oldLoanId = oldLoanId;
    this.newLoanId = newLoanId;
    this.renewalDate = renewalDate;
    this.mode = mode;
    this.oldOutstanding = amounts.oldOutstanding();
    this.waivedAmount = amounts.waived();
    this.carriedForwardAmount = amounts.carriedForward();
    this.netCashDisbursed = amounts.netCashDisbursed();
    this.settlementPaymentId = settlementPaymentId;
    this.reason = reason;
    this.createdBy = createdBy;
  }
}
