package com.theroyal.collection.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.theroyal.collection.dto.AllocationLine;
import com.theroyal.collection.dto.CollectionPreview;
import com.theroyal.loan.calculation.LoanType;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;

/** The confirmation sentence of E-05 ("Collect ₹300? Clears ₹100 pending + ₹200 today"). */
class CollectionSummaryTest {

  static final LocalDate TODAY = LocalDate.of(2026, 12, 4);

  static AllocationLine line(String due, String amount) {
    LocalDate d = LocalDate.parse(due);
    return new AllocationLine(
        1, 1, d, new BigDecimal(amount), CollectionQueryService.kind(d, TODAY), true);
  }

  @Test
  void tv07_pendingDayAndToday() {
    CollectionPreview.Clears c =
        CollectionService.clears(
            List.of(line("2026-12-03", "200.00"), line("2026-12-04", "200.00")));
    assertThat(c.arrearsInstallments()).isEqualTo(1);
    assertThat(c.arrearsAmount()).isEqualByComparingTo("200");
    assertThat(c.dueTodayAmount()).isEqualByComparingTo("200");
    assertThat(CollectionService.summary(LoanType.DAILY, c, TODAY, TODAY, BigDecimal.ZERO, false))
        .isEqualTo("Pays ₹200.00 of pending dues (1 day) and ₹200.00 for today.");
  }

  @Test
  void advanceListsEveryKindAndTheRestStillPending() {
    CollectionPreview.Clears c =
        CollectionService.clears(
            List.of(
                line("2026-12-02", "200.00"),
                line("2026-12-03", "200.00"),
                line("2026-12-04", "200.00"),
                line("2026-12-05", "200.00"),
                line("2026-12-06", "100.00")));
    assertThat(
            CollectionService.summary(
                LoanType.DAILY, c, TODAY, TODAY, new BigDecimal("100.00"), false))
        .isEqualTo(
            "Pays ₹400.00 of pending dues (2 days), ₹200.00 for today and ₹300.00 in advance"
                + " (2 days). ₹100.00 stays pending.");
  }

  @Test
  void backdatedWeeklyPaymentThatClosesTheLoan() {
    LocalDate pd = LocalDate.of(2026, 12, 3);
    CollectionPreview.Clears c =
        CollectionService.clears(
            List.of(
                new AllocationLine(
                    4,
                    1,
                    pd,
                    new BigDecimal("1000.00"),
                    CollectionQueryService.kind(pd, pd),
                    true)));
    assertThat(CollectionService.summary(LoanType.WEEKLY, c, pd, TODAY, BigDecimal.ZERO, true))
        .isEqualTo("Pays ₹1,000.00 for 03-12-2026. The loan will be fully paid.");
  }
}
