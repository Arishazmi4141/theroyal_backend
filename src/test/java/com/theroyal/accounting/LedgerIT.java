package com.theroyal.accounting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theroyal.accounting.entity.JournalType;
import com.theroyal.accounting.service.LedgerPostingService;
import com.theroyal.accounting.service.Posting;
import com.theroyal.support.IntegrationTest;
import java.math.BigDecimal;
import java.time.LocalDate;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The database enforces double entry and immutability even if the application had a bug. */
class LedgerIT extends IntegrationTest {

  @Autowired LedgerPostingService ledger;

  static final LocalDate DAY = LocalDate.of(2026, 12, 7);

  @Test
  void postsABalancedJournalWithAYearlyNumber() {
    LedgerPostingService.Posted posted =
        ledger.post(
            Posting.builder(JournalType.ADJUSTMENT, DAY, "Test adjustment")
                .debit("1000", null, new BigDecimal("50000.00"))
                .credit("3000", null, new BigDecimal("50000.00"))
                .build());
    assertThat(posted.journalNo()).matches("JV-2026-\\d{6}");
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }

  @Test
  void anUnbalancedJournalIsRefusedAtCommit() {
    Long id =
        jdbc.queryForObject(
            "INSERT INTO ledger_journals (journal_no, txn_type, txn_date, narration)"
                + " VALUES ('IT-UNBALANCED', 'ADJUSTMENT', DATE '2026-12-07', 'test') RETURNING id",
            Long.class);
    jdbc.update(
        "INSERT INTO ledger_entries (journal_id, account_id, debit, credit)"
            + " SELECT ?, id, 100, 0 FROM ledger_accounts WHERE code = '1000'",
        id);
    jdbc.update(
        "INSERT INTO ledger_entries (journal_id, account_id, debit, credit)"
            + " SELECT ?, id, 0, 99 FROM ledger_accounts WHERE code = '3000'",
        id);
    assertThatThrownBy(() -> jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE"))
        .rootCause()
        .hasMessageContaining("not balanced");
  }

  @Test
  void journalsCannotBeChanged() {
    ledger.post(
        Posting.builder(JournalType.ADJUSTMENT, DAY, "Test adjustment")
            .debit("1000", null, new BigDecimal("10.00"))
            .credit("3000", null, new BigDecimal("10.00"))
            .build());
    em.flush();
    assertThatThrownBy(
            () -> jdbc.update("UPDATE ledger_entries SET debit = debit + 1 WHERE debit > 0"))
        .rootCause()
        .hasMessageContaining("append-only");
  }

  @Test
  void headerAccountsCannotBePostedTo() {
    assertThatThrownBy(() ->
            ledger.post(
                Posting.builder(JournalType.ADJUSTMENT, DAY, "wrong account")
                    .debit("1010", null, new BigDecimal("1.00"))
                    .credit("3000", null, new BigDecimal("1.00"))
                    .build()))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() ->
            ledger.post(
                Posting.builder(JournalType.ADJUSTMENT, DAY, "unbalanced")
                    .debit("1000", null, new BigDecimal("2.00"))
                    .credit("3000", null, new BigDecimal("1.00"))
                    .build()))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
