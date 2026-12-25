package com.theroyal.loan.settlement;

import com.theroyal.loan.dto.LoanResponse;
import java.math.BigDecimal;

/**
 * Result of a write-off: the principal moved to bad debt (journal Dr 5100 / Cr 1200), the contract
 * interest waived with it, and the loan (now WRITTEN_OFF).
 */
public record WriteOffResult(
    BigDecimal principalWrittenOff,
    BigDecimal interestWaived,
    String journalNo,
    LoanResponse loan) {}
