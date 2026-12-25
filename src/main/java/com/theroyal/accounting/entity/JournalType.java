package com.theroyal.accounting.entity;

/** Journal transaction types (docs/06 §3.5). */
public enum JournalType {
  CAPITAL_IN,
  DRAWING,
  DISBURSEMENT,
  /** Undoes a DISBURSEMENT when its loan is cancelled (OD-7, V14). */
  DISBURSEMENT_REVERSAL,
  TOPUP_DISBURSEMENT,
  COLLECTION,
  COLLECTION_REVERSAL,
  RENEWAL_SETTLEMENT,
  EXPENSE,
  EXPENSE_REVERSAL,
  WRITE_OFF,
  RECOVERY,
  CASH_HANDOVER,
  TRANSFER,
  ADJUSTMENT
}
