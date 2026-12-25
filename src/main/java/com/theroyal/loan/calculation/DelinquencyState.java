package com.theroyal.loan.calculation;

/** Computed delinquency, separate from the lifecycle status (spec §6.4). */
public enum DelinquencyState {
  CURRENT,
  IN_ARREARS,
  PAST_MATURITY
}
