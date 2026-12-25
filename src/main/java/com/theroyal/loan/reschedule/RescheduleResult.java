package com.theroyal.loan.reschedule;

import com.theroyal.loan.dto.LoanResponse;

/** A reschedule done: the terms applied, the new schedule version and the loan after it. */
public record RescheduleResult(int scheduleVersion, ReschedulePreview terms, LoanResponse loan) {}
