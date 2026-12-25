package com.theroyal.loan.service;

import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.Permissions;
import java.util.EnumSet;
import java.util.Set;
import org.springframework.security.access.AccessDeniedException;

/** Which permission manages a loan of each type (docs/04 §2). */
public final class LoanPermissions {

  private LoanPermissions() {}

  /** Loan types the caller views in full (every loan of the type, all figures). */
  public static Set<LoanType> viewableTypes(AuthenticatedUser me) {
    Set<LoanType> types = EnumSet.noneOf(LoanType.class);
    if (me.has(Permissions.LOAN_DAILY_VIEW_ALL)) {
      types.add(LoanType.DAILY);
    }
    if (me.has(Permissions.LOAN_WEEKLY_ALL)) {
      types.add(LoanType.WEEKLY);
    }
    if (me.has(Permissions.LOAN_MONTHLY_ALL)) {
      types.add(LoanType.MONTHLY);
    }
    return types;
  }

  /** 403 unless the caller manages loans of this loan's type (admin only in the default roles). */
  public static void requireManage(LoanAccount loan, AuthenticatedUser me) {
    String needed =
        switch (loan.getLoanType()) {
          case DAILY -> Permissions.LOAN_DAILY_MANAGE;
          case WEEKLY -> Permissions.LOAN_WEEKLY_ALL;
          case MONTHLY -> Permissions.LOAN_MONTHLY_ALL;
        };
    if (!me.has(needed)) {
      throw new AccessDeniedException("Missing " + needed);
    }
  }
}
