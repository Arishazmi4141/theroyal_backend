package com.theroyal.collection.entity;

/** How the money was received (FR-COL). */
public enum PaymentMethod {
  CASH,
  UPI,
  BANK_TRANSFER,
  OTHER,
  /**
   * Not money received: the old loan's dues settled out of a renewal's new disbursement (spec §10
   * mode B). Recorded only by a renewal; never reversible.
   */
  RENEWAL;

  /** UPI and bank transfers carry a transaction reference (E-05). */
  public boolean needsReference() {
    return this == UPI || this == BANK_TRANSFER;
  }
}
