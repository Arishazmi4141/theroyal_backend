package com.theroyal.accounting.entity;

/** System account codes (spec §14). */
public final class AccountCodes {

  public static final String CASH_BUSINESS = "1000";
  public static final String CASH_EMPLOYEES = "1010";
  public static final String BANK_UPI = "1100";
  public static final String LOANS_RECEIVABLE = "1200";
  public static final String OWNER_CAPITAL = "3000";
  public static final String OWNER_DRAWINGS = "3100";
  public static final String INTEREST_INCOME = "4000";
  public static final String FEE_INCOME = "4100";
  public static final String RECOVERY_INCOME = "4200";
  public static final String OPERATING_EXPENSES = "5000";
  public static final String BAD_DEBT = "5100";

  private AccountCodes() {}
}
