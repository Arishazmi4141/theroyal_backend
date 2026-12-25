package com.theroyal.accounting.dto;

import com.theroyal.accounting.entity.AccountCodes;

/** Where business money is kept: 1000 Cash — Business or 1100 Bank / UPI (spec §14). */
public enum CashOrBank {
  CASH,
  BANK;

  public String accountCode() {
    return this == CASH ? AccountCodes.CASH_BUSINESS : AccountCodes.BANK_UPI;
  }

  public static CashOrBank ofAccountCode(String code) {
    return AccountCodes.CASH_BUSINESS.equals(code) ? CASH : BANK;
  }
}
