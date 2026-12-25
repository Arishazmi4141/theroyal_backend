package com.theroyal.cash.service;

import com.theroyal.accounting.entity.JournalType;

/** Kinds of cash movement (spec §14); each posts one journal of its own type. */
public enum CashMovementType {
  CAPITAL_IN(JournalType.CAPITAL_IN),
  DRAWING(JournalType.DRAWING),
  TRANSFER(JournalType.TRANSFER),
  HANDOVER(JournalType.CASH_HANDOVER);

  private final JournalType journalType;

  CashMovementType(JournalType journalType) {
    this.journalType = journalType;
  }

  public JournalType journalType() {
    return journalType;
  }
}
