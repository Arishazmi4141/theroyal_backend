package com.theroyal.loan.entity;

/** How the principal was handed over: cash from business cash (1000), else bank/UPI (1100). */
public enum DisbursementMethod {
  CASH,
  UPI,
  BANK_TRANSFER
}
