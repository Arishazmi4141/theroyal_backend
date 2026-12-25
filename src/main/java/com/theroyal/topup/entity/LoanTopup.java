package com.theroyal.topup.entity;

import com.theroyal.loan.entity.DisbursementMethod;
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
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * A top-up of an active loan (spec §8): requested by an admin or the loan's collector (Q-28), then
 * disbursed or rejected by an admin. The requested amount is kept; the disbursed terms are set
 * once. The database refuses any change after the decision.
 */
@Entity
@Table(name = "loan_topups")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LoanTopup {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "public_id", nullable = false, updatable = false)
  private UUID publicId;

  @Column(name = "loan_id", nullable = false, updatable = false)
  private Long loanId;

  @Column(name = "requested_amount", nullable = false, updatable = false)
  private BigDecimal requestedAmount;

  @Column(nullable = false, updatable = false, length = 300)
  private String reason;

  @Column(name = "requested_by", nullable = false, updatable = false)
  private Long requestedBy;

  @Column(name = "requested_at", nullable = false, updatable = false)
  private Instant requestedAt;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private TopupStatus status;

  private BigDecimal amount;

  @Column(name = "interest_amount")
  private BigDecimal interestAmount;

  @Column(name = "new_installment_amount")
  private BigDecimal newInstallmentAmount;

  @Column(name = "effective_date")
  private LocalDate effectiveDate;

  @Enumerated(EnumType.STRING)
  @Column(name = "disbursement_method", length = 20)
  private DisbursementMethod disbursementMethod;

  @Column(name = "decided_by")
  private Long decidedBy;

  @Column(name = "decided_at")
  private Instant decidedAt;

  @Column(name = "decision_note", length = 300)
  private String decisionNote;

  @Version
  @Column(nullable = false)
  private long version;

  public LoanTopup(
      Long loanId, BigDecimal requestedAmount, String reason, Long requestedBy, Instant now) {
    this.publicId = UUID.randomUUID();
    this.loanId = loanId;
    this.requestedAmount = requestedAmount;
    this.reason = reason;
    this.requestedBy = requestedBy;
    this.requestedAt = now;
    this.status = TopupStatus.REQUESTED;
  }

  /** Approved and disbursed in one step with the final terms. */
  public void disburse(
      BigDecimal amount,
      BigDecimal interest,
      BigDecimal installmentAmount,
      LocalDate effectiveDate,
      DisbursementMethod method,
      Long adminId,
      String note,
      Instant now) {
    decide(TopupStatus.DISBURSED, adminId, note, now);
    this.amount = amount;
    this.interestAmount = interest;
    this.newInstallmentAmount = installmentAmount;
    this.effectiveDate = effectiveDate;
    this.disbursementMethod = method;
  }

  public void reject(Long adminId, String note, Instant now) {
    decide(TopupStatus.REJECTED, adminId, note, now);
  }

  /** Closed without a decision on its merits (e.g. the loan was renewed). */
  public void cancel(Long actorId, String note, Instant now) {
    decide(TopupStatus.CANCELLED, actorId, note, now);
  }

  private void decide(TopupStatus to, Long actorId, String note, Instant now) {
    if (!status.isOpen()) {
      throw new IllegalStateException("top-up already " + status);
    }
    this.status = to;
    this.decidedBy = actorId;
    this.decidedAt = now;
    this.decisionNote = note;
  }
}
