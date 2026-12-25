package com.theroyal.topup.entity;

/** Top-up lifecycle (FR TOP-01). v1 approves and disburses in one step: REQUESTED → DISBURSED. */
public enum TopupStatus {
  REQUESTED,
  APPROVED,
  REJECTED,
  DISBURSED,
  CANCELLED;

  public boolean isOpen() {
    return this == REQUESTED || this == APPROVED;
  }
}
