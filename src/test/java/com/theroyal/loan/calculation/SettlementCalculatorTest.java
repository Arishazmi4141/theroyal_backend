package com.theroyal.loan.calculation;

import static com.theroyal.loan.calculation.PricingCalculatorTest.m;
import static com.theroyal.loan.calculation.ScheduleDatesTest.d;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theroyal.loan.calculation.LoanPositionTest.L1;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;

/** Spec §11-12 with loan L1: test vectors TV-19 and TV-20 (docs/05 §17). */
class SettlementCalculatorTest {

  private static SettlementCalculator.Outcome settle(L1 loan, String asOf, String amount) {
    return SettlementCalculator.settle(
        m("20000.00"), loan.collected, loan.position(asOf), m(amount));
  }

  @Test
  void tv19EarlySettlementWaivesTheRestOfTheInterest() {
    L1 loan = new L1().pay("10-03-2027", "22000");
    LoanPosition p = loan.position("10-03-2027");
    assertThat(p.principalOutstanding()).isEqualByComparingTo("0");
    assertThat(p.interestOutstanding()).isEqualByComparingTo("2000.00");

    SettlementCalculator.Outcome o = settle(loan, "10-03-2027", "1500.00");
    assertThat(o.principalPortion()).isEqualByComparingTo("0");
    assertThat(o.interestPortion()).isEqualByComparingTo("1500.00");
    assertThat(o.discount()).isEqualByComparingTo("500.00");
    assertThat(o.writeOffRequired()).isEqualByComparingTo("0");
    assertThat(o.interestLeft()).isEqualByComparingTo("0");
    assertThat(o.settlesInFull()).isTrue();
  }

  @Test
  void tv20SettlementBelowPrincipalNeedsAWriteOff() {
    L1 loan = new L1().pay("15-03-2027", "16000");
    LoanPosition p = loan.position("15-03-2027");
    assertThat(p.principalOutstanding()).isEqualByComparingTo("4000.00");
    assertThat(p.interestOutstanding()).isEqualByComparingTo("4000.00");

    SettlementCalculator.Outcome o = settle(loan, "15-03-2027", "3000.00");
    assertThat(o.principalPortion()).isEqualByComparingTo("3000.00");
    assertThat(o.interestPortion()).isEqualByComparingTo("0");
    assertThat(o.discount()).isEqualByComparingTo("0");
    assertThat(o.writeOffRequired()).isEqualByComparingTo("1000.00");
    assertThat(o.interestLeft()).isEqualByComparingTo("4000.00");
    assertThat(o.settlesInFull()).isFalse();
  }

  @Test
  void anAmountThatCrossesThePrincipalSplitsAndDiscountsTheRest() {
    L1 loan = new L1().pay("15-03-2027", "16000");
    SettlementCalculator.Outcome o = settle(loan, "15-03-2027", "5000.00");
    assertThat(o.principalPortion()).isEqualByComparingTo("4000.00");
    assertThat(o.interestPortion()).isEqualByComparingTo("1000.00");
    assertThat(o.discount()).isEqualByComparingTo("3000.00");
    assertThat(o.settlesInFull()).isTrue();

    SettlementCalculator.Outcome exact = settle(loan, "15-03-2027", "4000.00");
    assertThat(exact.principalPortion()).isEqualByComparingTo("4000.00");
    assertThat(exact.discount()).isEqualByComparingTo("4000.00");
    assertThat(exact.settlesInFull()).isTrue();
  }

  @Test
  void payingEverythingNeedsNoDiscount() {
    L1 loan = new L1().pay("15-03-2027", "16000");
    SettlementCalculator.Outcome o = settle(loan, "15-03-2027", "8000.00");
    assertThat(o.principalPortion()).isEqualByComparingTo("4000.00");
    assertThat(o.interestPortion()).isEqualByComparingTo("4000.00");
    assertThat(o.discount()).isEqualByComparingTo("0");
    assertThat(o.settlesInFull()).isTrue();
  }

  @Test
  void amountMustBeWithinTheOutstandingBalance() {
    L1 loan = new L1().pay("15-03-2027", "16000");
    assertThatThrownBy(() -> settle(loan, "15-03-2027", "8000.01"))
        .isInstanceOf(IllegalArgumentException.class);
    assertThatThrownBy(() -> settle(loan, "15-03-2027", "0.00"))
        .isInstanceOf(IllegalArgumentException.class);
  }

  /** After TV-20's write-off nothing is owed, so the unpaid days are history, not arrears. */
  @Test
  void writtenOffLoanHasNoDuesOrDelinquency() {
    L1 loan = new L1().pay("15-03-2027", "16000").pay("15-03-2027", "3000");
    LoanPosition open = loan.position("15-03-2027");
    assertThat(open.arrears()).isPositive();
    assertThat(open.delinquency()).isEqualTo(DelinquencyState.IN_ARREARS);

    LoanPosition p =
        LoanPositionCalculator.calculate(
            new LoanPositionCalculator.Input(
                LoanType.DAILY,
                m("20000.00"),
                m("24000.00"),
                loan.collected,
                m("4000.00"),
                m("1000.00"),
                m("200.00"),
                d("01-12-2026"),
                loan.schedule.expectedEndDate(),
                3,
                loan.calendar,
                loan.snapshots(),
                loan.payments.keySet()),
            d("20-05-2027"));
    assertThat(p.totalOutstanding()).isEqualByComparingTo("0");
    assertThat(p.principalOutstanding()).isEqualByComparingTo("0");
    assertThat(p.interestOutstanding()).isEqualByComparingTo("0");
    assertThat(p.arrears()).isEqualByComparingTo("0");
    assertThat(p.dueToday()).isEqualByComparingTo("0");
    assertThat(p.daysPastDue()).isZero();
    assertThat(p.missedInstallments()).isZero();
    assertThat(p.delinquency()).isEqualTo(DelinquencyState.CURRENT);
    assertThat(p.projectedCompletionDate()).isEqualTo(d("15-03-2027"));
    assertThat(loan.collected).isEqualByComparingTo(new BigDecimal("19000"));
  }
}
