package com.theroyal.customer.dto;

import java.math.BigDecimal;
import java.time.LocalDate;

/**
 * An installment that was not paid in full by its due date (A-04 Missed payments tab). Missed
 * history is kept forever (OD-2, D-15): a day cleared later stays in this list as CLEARED.
 *
 * @param kind MISSED (nothing on time) or PARTIAL (part on time)
 * @param expected what was due (expected less any waiver)
 * @param paidLate paid after the due date
 * @param state CLEARED (paid later, see {@code clearedOn}), DUE (still owed, within grace), OVERDUE
 *     (still owed beyond grace), RESCHEDULED (the rest moved to a new schedule version), ENDED (the
 *     loan ended without it being paid, e.g. written off)
 * @param stillDue owed now (DUE and OVERDUE only)
 */
public record MissedInstallment(
    String loanNumber,
    String loanType,
    int seq,
    LocalDate dueDate,
    String kind,
    BigDecimal expected,
    BigDecimal receivedOnTime,
    BigDecimal paidLate,
    LocalDate clearedOn,
    String state,
    BigDecimal stillDue) {}
