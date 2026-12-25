package com.theroyal.loan.calculation;

import static com.theroyal.loan.calculation.PricingCalculatorTest.m;
import static com.theroyal.loan.calculation.ScheduleDatesTest.d;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.util.List;
import org.junit.jupiter.api.Test;

/** An interest waiver forgives the end of the contract first (spec §10, §11). */
class InstallmentWaiversTest {

  static InstallmentSnapshot snap(long id, String due, String expected, String paid, boolean sup) {
    List<InstallmentSnapshot.Part> parts =
        paid == null ? List.of() : List.of(new InstallmentSnapshot.Part(d(due), m(paid)));
    return new InstallmentSnapshot(id, 1, (int) id, d(due), m(expected), parts, sup, null);
  }

  final List<InstallmentSnapshot> loan =
      List.of(
          snap(1, "01-12-2026", "200.00", "200.00", false),
          snap(2, "02-12-2026", "200.00", "50.00", false),
          snap(3, "03-12-2026", "200.00", null, false),
          snap(4, "04-12-2026", "200.00", "120.00", false),
          snap(5, "05-12-2026", "200.00", null, true));

  @Test
  void latestDueFirstSkippingSupersededAndPaid() {
    assertThat(InstallmentWaivers.spread(loan, m("300.00")))
        .containsExactly(
            java.util.Map.entry(4L, m("80.00")),
            java.util.Map.entry(3L, m("200.00")),
            java.util.Map.entry(2L, m("20.00")));
  }

  @Test
  void exactlyTheOpenAmountClosesEverything() {
    assertThat(InstallmentWaivers.spread(loan, m("430.00"))).hasSize(3).containsKeys(2L, 3L, 4L);
  }

  @Test
  void moreThanOpenIsRefused() {
    assertThatThrownBy(() -> InstallmentWaivers.spread(loan, m("430.01")))
        .isInstanceOf(IllegalArgumentException.class);
  }
}
