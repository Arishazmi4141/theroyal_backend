package com.theroyal.accounting.dto;

import java.math.BigDecimal;

/**
 * An account with its balance on its normal side (debit for assets and expenses, credit for equity,
 * liabilities and income); a header shows the sum of its children.
 */
public record LedgerAccountResponse(
    String code,
    String name,
    String type,
    String parentCode,
    boolean header,
    BigDecimal totalDebit,
    BigDecimal totalCredit,
    BigDecimal balance) {}
