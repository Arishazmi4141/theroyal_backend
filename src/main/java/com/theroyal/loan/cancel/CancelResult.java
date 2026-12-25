package com.theroyal.loan.cancel;

import com.theroyal.loan.dto.LoanResponse;
import java.math.BigDecimal;

/** The cancelled loan and the journal that reversed its disbursement. */
public record CancelResult(
    String journalNo, String reversedJournalNo, BigDecimal amount, LoanResponse loan) {}
