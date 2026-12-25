package com.theroyal.accounting.service;

import com.theroyal.accounting.entity.LedgerAccount;
import com.theroyal.accounting.entity.LedgerEntry;
import com.theroyal.accounting.entity.LedgerJournal;
import com.theroyal.accounting.repository.LedgerAccountRepository;
import com.theroyal.accounting.repository.LedgerEntryRepository;
import com.theroyal.accounting.repository.LedgerJournalRepository;
import com.theroyal.common.numbering.NumberSequenceService;
import com.theroyal.common.time.BusinessTime;
import java.math.BigDecimal;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The only way money enters the ledger (CLAUDE.md §10). Checks the double-entry rules before
 * writing; the database checks them again at commit (deferred trigger) and refuses any later change
 * to a journal.
 */
@Service
public class LedgerPostingService {

  /** A posted journal. */
  public record Posted(Long journalId, String journalNo) {}

  private final LedgerAccountRepository accounts;
  private final LedgerJournalRepository journals;
  private final LedgerEntryRepository entries;
  private final NumberSequenceService numbers;
  private final BusinessTime time;

  public LedgerPostingService(
      LedgerAccountRepository accounts,
      LedgerJournalRepository journals,
      LedgerEntryRepository entries,
      NumberSequenceService numbers,
      BusinessTime time) {
    this.accounts = accounts;
    this.journals = journals;
    this.entries = entries;
    this.numbers = numbers;
    this.time = time;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public Posted post(Posting p) {
    validate(p);
    Map<String, LedgerAccount> byCode =
        accounts
            .findByCodeIn(p.lines().stream().map(Posting.Line::accountCode).distinct().toList())
            .stream()
            .collect(Collectors.toMap(LedgerAccount::getCode, Function.identity()));
    for (Posting.Line line : p.lines()) {
      LedgerAccount account = byCode.get(line.accountCode());
      if (account == null || !account.isPostable()) {
        throw new IllegalStateException("account cannot be posted to: " + line.accountCode());
      }
    }
    String journalNo =
        numbers.nextInPeriod(
            NumberSequenceService.JOURNAL, Integer.toString(p.txnDate().getYear()));
    LedgerJournal journal =
        journals.save(
            new LedgerJournal(
                journalNo,
                p.type(),
                p.txnDate(),
                time.now(),
                p.loanId(),
                p.paymentId(),
                p.topupId(),
                p.renewalId(),
                p.expenseId(),
                p.cashMovementId(),
                p.recoveryId(),
                p.reversalOfJournalId(),
                p.narration(),
                p.actorUserId()));
    for (Posting.Line line : p.lines()) {
      entries.save(
          new LedgerEntry(
              journal.getId(),
              byCode.get(line.accountCode()).getId(),
              line.loanId(),
              line.debit(),
              line.credit()));
    }
    return new Posted(journal.getId(), journalNo);
  }

  /** Double-entry rules (spec §14): ≥ 2 one-sided lines, 2 decimals, Σ debit = Σ credit > 0. */
  static void validate(Posting p) {
    if (p.lines().size() < 2) {
      throw new IllegalArgumentException("a journal needs at least two lines");
    }
    BigDecimal debit = BigDecimal.ZERO;
    BigDecimal credit = BigDecimal.ZERO;
    for (Posting.Line line : p.lines()) {
      BigDecimal d = line.debit();
      BigDecimal c = line.credit();
      if (d.signum() < 0 || c.signum() < 0 || (d.signum() > 0) == (c.signum() > 0)) {
        throw new IllegalArgumentException("each line is either a debit or a credit");
      }
      if (d.stripTrailingZeros().scale() > 2 || c.stripTrailingZeros().scale() > 2) {
        throw new IllegalArgumentException("ledger amounts have at most 2 decimals");
      }
      debit = debit.add(d);
      credit = credit.add(c);
    }
    if (debit.compareTo(credit) != 0) {
      throw new IllegalArgumentException("journal is not balanced: " + debit + " ≠ " + credit);
    }
  }
}
