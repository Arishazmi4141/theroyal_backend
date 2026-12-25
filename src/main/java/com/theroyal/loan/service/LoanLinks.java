package com.theroyal.loan.service;

import com.theroyal.loan.calculation.LoanType;
import java.util.Locale;

/** In-app paths to loan pages (docs/09 §2), for notification links. */
public final class LoanLinks {

  private LoanLinks() {}

  /** The admin details page of a loan, e.g. {@code /admin/loans/daily/DL-2026-00001}. */
  public static String admin(LoanType type, String loanNumber) {
    return adminList(type) + "/" + loanNumber;
  }

  /** The admin list of a loan type, e.g. {@code /admin/loans/weekly}. */
  public static String adminList(LoanType type) {
    return "/admin/loans/" + type.name().toLowerCase(Locale.ROOT);
  }
}
