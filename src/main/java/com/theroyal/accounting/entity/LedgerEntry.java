package com.theroyal.accounting.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;

/** One side of a journal: exactly one of debit/credit is positive. Append-only. */
@Entity
@Immutable
@Table(name = "ledger_entries")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LedgerEntry {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "journal_id", nullable = false)
  private Long journalId;

  @Column(name = "account_id", nullable = false)
  private Long accountId;

  @Column(name = "loan_id")
  private Long loanId;

  @Column(nullable = false, precision = 14, scale = 2)
  private BigDecimal debit;

  @Column(nullable = false, precision = 14, scale = 2)
  private BigDecimal credit;

  public LedgerEntry(
      Long journalId, Long accountId, Long loanId, BigDecimal debit, BigDecimal credit) {
    this.journalId = journalId;
    this.accountId = accountId;
    this.loanId = loanId;
    this.debit = debit;
    this.credit = credit;
  }
}
