package com.theroyal.renewal.dto;

import com.theroyal.loan.dto.LoanResponse;

/** A completed renewal with both loans after it. */
public record RenewalResult(
    RenewalResponse renewal, LoanResponse oldLoan, LoanResponse newLoan, String journalNo) {}
