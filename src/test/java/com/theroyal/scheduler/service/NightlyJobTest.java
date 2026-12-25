package com.theroyal.scheduler.service;

import static com.theroyal.loan.calculation.DelinquencyState.CURRENT;
import static com.theroyal.loan.calculation.DelinquencyState.IN_ARREARS;
import static com.theroyal.loan.calculation.DelinquencyState.PAST_MATURITY;
import static org.assertj.core.api.Assertions.assertThat;

import com.theroyal.loan.calculation.DelinquencyState;
import com.theroyal.loan.calculation.LoanType;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class NightlyJobTest {

  static LoanStatusRefresh.Change change(DelinquencyState before, DelinquencyState after) {
    return new LoanStatusRefresh.Change(1, "DL-2026-00001", LoanType.DAILY, before, after, true);
  }

  @Test
  void announcesOnlyTransitions() {
    assertThat(change(CURRENT, IN_ARREARS).becameOverdue()).isTrue();
    assertThat(change(IN_ARREARS, IN_ARREARS).becameOverdue()).isFalse();
    // Back from past maturity is not "newly overdue" (it was announced as past maturity).
    assertThat(change(PAST_MATURITY, IN_ARREARS).becameOverdue()).isFalse();
    assertThat(change(CURRENT, PAST_MATURITY).becamePastMaturity()).isTrue();
    assertThat(change(IN_ARREARS, PAST_MATURITY).becamePastMaturity()).isTrue();
    assertThat(change(IN_ARREARS, PAST_MATURITY).becameOverdue()).isFalse();
    assertThat(change(PAST_MATURITY, PAST_MATURITY).becamePastMaturity()).isFalse();
    assertThat(change(IN_ARREARS, CURRENT).becameOverdue()).isFalse();
  }

  @Test
  void namesAtMostTenLoans() {
    assertThat(NightlyJob.named(List.of("DL-1"))).isEqualTo("DL-1");
    List<String> twelve = IntStream.rangeClosed(1, 12).mapToObj(i -> "DL-" + i).toList();
    assertThat(NightlyJob.named(twelve))
        .startsWith("DL-1, DL-2,")
        .endsWith("DL-10 and 2 more")
        .doesNotContain("DL-11");
    assertThat(NightlyJob.plural(1, "loan", "loans")).isEqualTo("1 loan");
    assertThat(NightlyJob.plural(3, "loan", "loans")).isEqualTo("3 loans");
  }
}
