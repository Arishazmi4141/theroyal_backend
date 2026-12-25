package com.theroyal.loan.service;

import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import java.util.Map;

/**
 * A new loan fully planned by its type's service (daily, weekly or monthly): ready to open, with
 * the warnings the admin must acknowledge, the preview shown before confirming, and what must
 * happen right after opening (a daily loan may change the customer's collector). Shared by plain
 * creation and by renewals, so a renewed loan follows exactly the same rules.
 */
public record PlannedLoan(
    LoanOrigination.Opening opening,
    Map<String, String> warnings,
    Object preview,
    AfterOpen afterOpen) {

  /** Runs in the opening transaction, after the loan exists. */
  @FunctionalInterface
  public interface AfterOpen {
    void run(LoanAccount loan, AuthenticatedUser actor, ClientInfo client);
  }

  public static final AfterOpen NOTHING = (loan, actor, client) -> {};
}
