package com.theroyal.accounting.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record JournalResponse(
    String journalNo,
    String txnType,
    LocalDate txnDate,
    Instant postedAt,
    String loanNumber,
    String reversalOfJournalNo,
    String narration,
    List<Line> lines) {

  public record Line(String accountCode, String accountName, BigDecimal debit, BigDecimal credit) {}
}
