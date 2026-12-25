package com.theroyal.topup.dto;

import com.theroyal.loan.dto.LoanResponse;

/** A disbursed top-up and the loan after it. */
public record TopupResult(TopupResponse topup, LoanResponse loan, String journalNo) {}
