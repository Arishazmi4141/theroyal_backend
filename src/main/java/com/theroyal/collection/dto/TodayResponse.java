package com.theroyal.collection.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The collector's day (E-05): every assigned active daily loan with something due today or money
 * received today. {@code dueAtStart} is what was due when the day began (today's installment plus
 * arrears); {@code dueNow} is what is still due.
 */
public record TodayResponse(LocalDate date, Summary summary, List<Item> items) {

  /** {@code target} = Σ dueAtStart (Q-21 default); {@code collected} = money received today. */
  public record Summary(
      BigDecimal target,
      BigDecimal collected,
      BigDecimal remaining,
      int receipts,
      int toCollect,
      int done) {}

  /** {@code state}: TO_COLLECT, PARTIAL (something received, more due) or DONE. */
  public record Item(
      String loanNumber,
      UUID customerId,
      String customerRef,
      String customerName,
      String area,
      String mobile,
      BigDecimal installmentAmount,
      BigDecimal dueAtStart,
      BigDecimal collectedToday,
      BigDecimal dueNow,
      BigDecimal pending,
      BigDecimal outstanding,
      int daysPastDue,
      String delinquencyState,
      String state) {}
}
