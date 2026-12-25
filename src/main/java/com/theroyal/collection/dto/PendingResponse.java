package com.theroyal.collection.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/** Everyone who owes arrears (E-07). */
public record PendingResponse(BigDecimal totalPending, int count, List<Item> items) {

  public record Item(
      String loanNumber,
      UUID customerId,
      String customerRef,
      String customerName,
      String area,
      String mobile,
      BigDecimal installmentAmount,
      BigDecimal pending,
      int missedInstallments,
      LocalDate oldestUnpaidDueDate,
      int daysPastDue,
      String delinquencyState,
      BigDecimal dueToday,
      BigDecimal outstanding,
      LocalDate lastPaymentDate) {}
}
