package com.theroyal.accounting.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * One account (a header includes its children) over a period (ACC-06, A-23 ledger tab). Balances
 * are on the account's normal side; each line shows the balance after it. Lines are paged in
 * posting order.
 */
public record AccountStatement(
    String code,
    String name,
    String type,
    boolean header,
    LocalDate from,
    LocalDate to,
    BigDecimal openingBalance,
    BigDecimal totalDebit,
    BigDecimal totalCredit,
    BigDecimal closingBalance,
    int page,
    int size,
    long totalEntries,
    List<Line> entries) {

  public record Line(
      LocalDate date,
      String journalNo,
      String txnType,
      String narration,
      String accountCode,
      String loanNumber,
      BigDecimal debit,
      BigDecimal credit,
      BigDecimal balance) {}
}
