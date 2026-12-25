package com.theroyal.accounting.service;

import com.theroyal.accounting.entity.JournalType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * A journal to post: header plus balanced lines (spec §14). Built with {@link #builder}; the
 * posting service validates it again before writing.
 */
public record Posting(
    JournalType type,
    LocalDate txnDate,
    Long loanId,
    Long paymentId,
    Long topupId,
    Long renewalId,
    Long expenseId,
    Long cashMovementId,
    Long recoveryId,
    Long reversalOfJournalId,
    String narration,
    Long actorUserId,
    List<Line> lines) {

  /** One side; exactly one of {@code debit} and {@code credit} is positive. */
  public record Line(String accountCode, Long loanId, BigDecimal debit, BigDecimal credit) {}

  public Posting {
    lines = List.copyOf(lines);
  }

  public static Builder builder(JournalType type, LocalDate txnDate, String narration) {
    return new Builder(type, txnDate, narration);
  }

  public static final class Builder {
    private final JournalType type;
    private final LocalDate txnDate;
    private final String narration;
    private Long loanId;
    private Long paymentId;
    private Long topupId;
    private Long renewalId;
    private Long expenseId;
    private Long cashMovementId;
    private Long recoveryId;
    private Long reversalOf;
    private Long actor;
    private final List<Line> lines = new ArrayList<>();

    private Builder(JournalType type, LocalDate txnDate, String narration) {
      this.type = Objects.requireNonNull(type);
      this.txnDate = Objects.requireNonNull(txnDate);
      this.narration = Objects.requireNonNull(narration);
    }

    public Builder loan(Long id) {
      this.loanId = id;
      return this;
    }

    public Builder payment(Long id) {
      this.paymentId = id;
      return this;
    }

    public Builder topup(Long id) {
      this.topupId = id;
      return this;
    }

    public Builder renewal(Long id) {
      this.renewalId = id;
      return this;
    }

    public Builder expense(Long id) {
      this.expenseId = id;
      return this;
    }

    public Builder cashMovement(Long id) {
      this.cashMovementId = id;
      return this;
    }

    public Builder recovery(Long id) {
      this.recoveryId = id;
      return this;
    }

    public Builder reversalOf(Long journalId) {
      this.reversalOf = journalId;
      return this;
    }

    public Builder actor(Long userId) {
      this.actor = userId;
      return this;
    }

    /** Skips zero amounts, so principal-first deltas of 0 add no line. */
    public Builder debit(String accountCode, Long lineLoanId, BigDecimal amount) {
      if (amount.signum() != 0) {
        lines.add(new Line(accountCode, lineLoanId, amount, BigDecimal.ZERO.setScale(2)));
      }
      return this;
    }

    public Builder credit(String accountCode, Long lineLoanId, BigDecimal amount) {
      if (amount.signum() != 0) {
        lines.add(new Line(accountCode, lineLoanId, BigDecimal.ZERO.setScale(2), amount));
      }
      return this;
    }

    public Posting build() {
      return new Posting(
          type,
          txnDate,
          loanId,
          paymentId,
          topupId,
          renewalId,
          expenseId,
          cashMovementId,
          recoveryId,
          reversalOf,
          narration,
          actor,
          lines);
    }
  }
}
