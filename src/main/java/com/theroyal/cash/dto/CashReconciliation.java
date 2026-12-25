package com.theroyal.cash.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Employee cash for one day (spec §16, A-24): opening + collected − reversed − handed over =
 * closing. {@code shortage} / {@code excess} is the difference left by the collector's last
 * handover of the day, which already includes any earlier open difference (Q-15).
 */
public record CashReconciliation(LocalDate date, List<Row> employees, Row totals) {

  public record Row(
      UUID employeeId,
      String employeeCode,
      String fullName,
      String accountCode,
      BigDecimal opening,
      BigDecimal collected,
      BigDecimal reversed,
      BigDecimal handedOver,
      BigDecimal closing,
      BigDecimal shortage,
      BigDecimal excess,
      int handovers) {}
}
