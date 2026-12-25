package com.theroyal.audit;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;

/**
 * Groups and labels of audit actions for the audit-log filter (A-27). The switch is exhaustive, so
 * a new {@link AuditAction} does not compile until it is given a group.
 */
public final class AuditCatalogue {

  /** Filter groups, in display order. */
  public enum Group {
    SECURITY("Sign-in and security"),
    PEOPLE("Users and employees"),
    CUSTOMERS("Customers"),
    LOANS("Loans"),
    COLLECTIONS("Collections and recoveries"),
    FINANCE("Cash and expenses"),
    SETTINGS("Settings and products"),
    SYSTEM("System");

    private final String label;

    Group(String label) {
      this.label = label;
    }

    public String label() {
      return label;
    }
  }

  /** One action of a group. */
  public record ActionInfo(String code, String label) {}

  /** A group with its actions. */
  public record GroupInfo(String code, String label, List<ActionInfo> actions) {}

  private AuditCatalogue() {}

  public static Group groupOf(AuditAction action) {
    return switch (action) {
      case LOGIN_SUCCESS,
          LOGIN_FAILED,
          ACCOUNT_LOCKED,
          LOGOUT,
          PASSWORD_CHANGED,
          PASSWORD_RESET_BY_ADMIN,
          TOKEN_REUSE_DETECTED,
          ACCESS_DENIED,
          ACCESS_DENIED_SCOPE,
          ADMIN_BOOTSTRAPPED,
          PASSWORD_RESET_LINK_CREATED,
          PASSWORD_RESET_BY_LINK,
          SESSIONS_REVOKED_OTHERS,
          SESSIONS_REVOKED_ALL ->
          Group.SECURITY;
      case USER_CREATED,
          USER_UPDATED,
          USER_DEACTIVATED,
          USER_ACTIVATED,
          PROFILE_UPDATED,
          EMPLOYEE_CREATED,
          EMPLOYEE_UPDATED,
          EMPLOYEE_DEACTIVATED,
          EMPLOYEE_ACTIVATED,
          EMPLOYEE_PHOTO_UPDATED,
          EMPLOYEE_PHOTO_REMOVED ->
          Group.PEOPLE;
      case CUSTOMER_CREATED,
          CUSTOMER_UPDATED,
          CUSTOMER_DEACTIVATED,
          CUSTOMER_ACTIVATED,
          CUSTOMER_DOCUMENT_ADDED,
          CUSTOMER_PHOTO_UPDATED,
          CUSTOMER_PHOTO_REMOVED,
          CUSTOMER_NOMINEE_ID_PHOTO_UPDATED,
          CUSTOMER_NOMINEE_ID_PHOTO_REMOVED,
          ASSIGNMENT_CHANGED ->
          Group.CUSTOMERS;
      case LOAN_CREATED,
          LOAN_DISBURSEMENT_PHOTO_UPDATED,
          TOPUP_REQUESTED,
          TOPUP_DISBURSED,
          TOPUP_REJECTED,
          LOAN_RENEWED,
          LOAN_SETTLED,
          INTEREST_WAIVED,
          LOAN_WRITTEN_OFF,
          LOAN_CLOSED,
          LOAN_RESCHEDULED,
          HOLIDAY_RESCHEDULE_APPLIED,
          LOAN_CANCELLED ->
          Group.LOANS;
      case PAYMENT_POSTED,
          PAYMENT_REVERSED,
          REVERSAL_REQUESTED,
          REVERSAL_REJECTED,
          RECOVERY_POSTED,
          RECOVERY_REVERSED ->
          Group.COLLECTIONS;
      case CASH_MOVEMENT_POSTED,
          CASH_MOVEMENT_REVERSED,
          CASH_DISCREPANCY_RESOLVED,
          EXPENSE_POSTED,
          EXPENSE_REVERSED,
          EXPENSE_CATEGORY_CREATED,
          EXPENSE_CATEGORY_UPDATED,
          EXPENSE_CATEGORY_DEACTIVATED,
          EXPENSE_CATEGORY_ACTIVATED ->
          Group.FINANCE;
      case SETTING_UPDATED,
          HOLIDAY_ADDED,
          HOLIDAY_REMOVED,
          LOAN_PRODUCT_CREATED,
          LOAN_PRODUCT_UPDATED,
          LOAN_PRODUCT_DEACTIVATED,
          LOAN_PRODUCT_ACTIVATED ->
          Group.SETTINGS;
      case NIGHTLY_JOB_RUN, RECONCILIATION_MISMATCH, EXPORT_GENERATED -> Group.SYSTEM;
    };
  }

  /** "LOAN_CANCELLED" → "Loan cancelled"; an unknown code is returned as it is. */
  public static String label(String code) {
    if (code == null || code.isEmpty()) {
      return code;
    }
    String words = code.replace('_', ' ').toLowerCase(Locale.ROOT);
    return Character.toUpperCase(words.charAt(0)) + words.substring(1);
  }

  /** Every group with its actions, for the filter. */
  public static List<GroupInfo> groups() {
    List<GroupInfo> out = new ArrayList<>();
    for (Group g : Group.values()) {
      List<ActionInfo> actions =
          Arrays.stream(AuditAction.values())
              .filter(a -> groupOf(a) == g)
              .map(a -> new ActionInfo(a.name(), label(a.name())))
              .toList();
      out.add(new GroupInfo(g.name(), g.label(), actions));
    }
    return out;
  }

  /** The actions of a group, as stored codes. */
  public static List<String> actionsOf(Group group) {
    return Arrays.stream(AuditAction.values())
        .filter(a -> groupOf(a) == group)
        .map(Enum::name)
        .toList();
  }
}
