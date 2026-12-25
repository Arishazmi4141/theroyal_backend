package com.theroyal.loan.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** The computed collection calendar of a loan (A-11, E-06). */
public record CalendarResponse(
    String loanNumber,
    BigDecimal installmentAmount,
    LocalDate firstDueDate,
    LocalDate expectedEndDate,
    LoanBalances balances,
    LocalDate from,
    LocalDate to,
    List<Row> rows) {

  /**
   * @param kind INSTALLMENT, HOLIDAY, EXTENSION or PAYMENT_ONLY
   */
  public record Row(
      LocalDate date,
      String kind,
      Integer seq,
      BigDecimal expected,
      BigDecimal receivedThatDay,
      String status,
      boolean advance,
      LocalDate clearedOn,
      BigDecimal remaining,
      BigDecimal runningOutstanding) {}
}
