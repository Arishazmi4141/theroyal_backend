package com.theroyal.renewal.entity;

/** Spec §10 (Q-8: both modes are offered). */
public enum RenewalMode {
  /** The old loan was paid in full by ordinary collections; the new loan is disbursed in full. */
  SETTLE_AND_NEW,
  /** The old loan's dues (less any waiver) are settled out of the new loan's disbursement. */
  CARRY_FORWARD
}
