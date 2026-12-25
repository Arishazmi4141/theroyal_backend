package com.theroyal.loan.entity;

/** Lifecycle status (CLAUDE.md §5.2). Tenure expiry never closes a loan (BR-03). */
public enum LoanStatus {
  DRAFT,
  ACTIVE,
  CLOSED,
  RENEWED,
  WRITTEN_OFF,
  CANCELLED
}
