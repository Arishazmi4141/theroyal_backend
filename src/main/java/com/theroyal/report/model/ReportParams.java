package com.theroyal.report.model;

import com.theroyal.dashboard.service.Granularity;
import com.theroyal.loan.calculation.LoanType;
import java.time.LocalDate;
import java.util.UUID;

/**
 * Filters accepted by the reports; each report reads the ones it supports and ignores the rest.
 *
 * @param employeeId an employee's public id (collector or current assignment)
 * @param status a loan status (closed loans) or a top-up status
 * @param delinquency CURRENT, IN_ARREARS or PAST_MATURITY
 * @param account cash flow only: BUSINESS (1000), BANK (1100) or COLLECTORS (1010-x); null = all
 * @param compare profit and loss: add the previous period
 */
public record ReportParams(
    LocalDate from,
    LocalDate to,
    Granularity granularity,
    LoanType loanType,
    UUID employeeId,
    String status,
    String delinquency,
    String account,
    boolean compare) {

  public static ReportParams none() {
    return new ReportParams(null, null, null, null, null, null, null, null, false);
  }
}
