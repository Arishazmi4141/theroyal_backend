package com.theroyal.loan.settlement;

import com.theroyal.collection.dto.ReceiptResponse;
import com.theroyal.loan.dto.LoanResponse;
import java.math.BigDecimal;

/**
 * Result of a settlement: the receipt, the interest discount waived, the principal still to be
 * written off (0 when settled in full) and the loan afterwards.
 */
public record SettleResult(
    ReceiptResponse receipt,
    BigDecimal principalPortion,
    BigDecimal interestPortion,
    BigDecimal discount,
    BigDecimal writeOffRequired,
    boolean closed,
    LoanResponse loan) {}
