package com.theroyal.collection.dto;

import com.theroyal.loan.dto.LoanBalances;

/** Response of POST /collections: the receipt and the loan right after it. */
public record CollectionResult(ReceiptResponse receipt, LoanBalances loan, boolean fullyPaid) {}
