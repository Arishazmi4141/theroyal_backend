package com.theroyal.loan.calculation;

/** How total payable is derived (spec §4). DAILY/WEEKLY use FLAT_TOTAL only. */
public enum PricingModel {
  FLAT_TOTAL,
  FIXED_TOTAL,
  MONTHLY_RATE,
  FIXED_INTEREST,
  CUSTOM
}
