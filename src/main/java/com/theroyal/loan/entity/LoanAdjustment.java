package com.theroyal.loan.entity;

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
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.Immutable;

/**
 * An authorised change of what a loan owes, with its reason (append-only). A waiver's amount is
 * also spread over the installments ({@code waived_amount}) and added to the loan's {@code
 * interest_waived}; the database checks the three agree.
 */
@Entity
@Immutable
@Table(name = "loan_adjustments")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LoanAdjustment {

  public enum Type {
    INTEREST_WAIVER,
    SETTLEMENT_DISCOUNT,
    RESCHEDULE,
    INSTALLMENT_ADJUST,
    WRITE_OFF
  }

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "public_id", nullable = false, updatable = false)
  private UUID publicId;

  @Column(name = "loan_id", nullable = false, updatable = false)
  private Long loanId;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 30, updatable = false)
  private Type type;

  @Column(nullable = false, updatable = false)
  private BigDecimal amount;

  @Column(nullable = false, length = 300, updatable = false)
  private String reason;

  @Column(name = "renewal_id", updatable = false)
  private Long renewalId;

  @Column(name = "approved_by", nullable = false, updatable = false)
  private Long approvedBy;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  public LoanAdjustment(
      Long loanId, Type type, BigDecimal amount, String reason, Long renewalId, Long approvedBy) {
    this.publicId = UUID.randomUUID();
    this.loanId = loanId;
    this.type = type;
    this.amount = amount;
    this.reason = reason;
    this.renewalId = renewalId;
    this.approvedBy = approvedBy;
  }
}
