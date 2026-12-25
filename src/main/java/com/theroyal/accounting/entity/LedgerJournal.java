package com.theroyal.accounting.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

/** A journal header. Append-only: corrections are new journals (D-05). */
@Entity
@Immutable
@Table(name = "ledger_journals")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LedgerJournal {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "public_id", nullable = false, unique = true)
  private UUID publicId;

  @Column(name = "journal_no", nullable = false, unique = true, length = 20)
  private String journalNo;

  @Enumerated(EnumType.STRING)
  @Column(name = "txn_type", nullable = false, length = 30)
  private JournalType txnType;

  @Column(name = "txn_date", nullable = false)
  private LocalDate txnDate;

  @Column(name = "posted_at", nullable = false)
  private Instant postedAt;

  @Column(name = "loan_id")
  private Long loanId;

  @Column(name = "payment_id")
  private Long paymentId;

  @Column(name = "topup_id")
  private Long topupId;

  @Column(name = "renewal_id")
  private Long renewalId;

  @Column(name = "expense_id")
  private Long expenseId;

  @Column(name = "cash_movement_id")
  private Long cashMovementId;

  @Column(name = "recovery_id")
  private Long recoveryId;

  @Column(name = "reversal_of_journal_id")
  private Long reversalOfJournalId;

  @Column(nullable = false, length = 300)
  private String narration;

  @Column(name = "created_by")
  private Long createdBy;

  public LedgerJournal(
      String journalNo,
      JournalType txnType,
      LocalDate txnDate,
      Instant postedAt,
      Long loanId,
      Long paymentId,
      Long topupId,
      Long renewalId,
      Long expenseId,
      Long cashMovementId,
      Long recoveryId,
      Long reversalOfJournalId,
      String narration,
      Long createdBy) {
    this.publicId = UUID.randomUUID();
    this.journalNo = journalNo;
    this.txnType = txnType;
    this.txnDate = txnDate;
    this.postedAt = postedAt;
    this.loanId = loanId;
    this.paymentId = paymentId;
    this.topupId = topupId;
    this.renewalId = renewalId;
    this.expenseId = expenseId;
    this.cashMovementId = cashMovementId;
    this.recoveryId = recoveryId;
    this.reversalOfJournalId = reversalOfJournalId;
    this.narration = narration;
    this.createdBy = createdBy;
  }
}
