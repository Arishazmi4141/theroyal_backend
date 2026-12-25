package com.theroyal.loan.calculation;

/** Installment states (CLAUDE.md §6.2, spec §7.1). The stored value is a cache of the rules. */
public enum InstallmentStatus {
  PENDING,
  PARTIAL,
  PAID,
  MISSED,
  OVERDUE,
  ADJUSTED,
  SUPERSEDED
}
