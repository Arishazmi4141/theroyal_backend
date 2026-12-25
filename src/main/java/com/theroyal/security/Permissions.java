package com.theroyal.security;

/**
 * Permission codes (authorities) seeded by V2 (docs/04 §2). Endpoints are protected by permission,
 * never by role name: {@code @PreAuthorize("hasAuthority('" + Permissions.X + "')")} is spelled out
 * as a literal in each annotation, and {@code PermissionCatalogueIT} checks these constants against
 * the database.
 */
public final class Permissions {

  public static final String AUTH_SELF = "AUTH_SELF";
  public static final String DASHBOARD_ADMIN_VIEW = "DASHBOARD_ADMIN_VIEW";
  public static final String DASHBOARD_SELF_VIEW = "DASHBOARD_SELF_VIEW";
  public static final String CUSTOMER_VIEW_ALL = "CUSTOMER_VIEW_ALL";
  public static final String CUSTOMER_VIEW_ASSIGNED = "CUSTOMER_VIEW_ASSIGNED";
  public static final String CUSTOMER_MANAGE = "CUSTOMER_MANAGE";
  public static final String CUSTOMER_DOCUMENT_VIEW = "CUSTOMER_DOCUMENT_VIEW";
  public static final String CUSTOMER_ASSIGN = "CUSTOMER_ASSIGN";
  public static final String EMPLOYEE_MANAGE = "EMPLOYEE_MANAGE";
  public static final String EMPLOYEE_PERFORMANCE_VIEW = "EMPLOYEE_PERFORMANCE_VIEW";
  public static final String LOAN_PRODUCT_MANAGE = "LOAN_PRODUCT_MANAGE";
  public static final String LOAN_DAILY_VIEW_ALL = "LOAN_DAILY_VIEW_ALL";
  public static final String LOAN_DAILY_VIEW_ASSIGNED = "LOAN_DAILY_VIEW_ASSIGNED";
  public static final String LOAN_DAILY_MANAGE = "LOAN_DAILY_MANAGE";
  public static final String LOAN_WEEKLY_ALL = "LOAN_WEEKLY_ALL";
  public static final String LOAN_MONTHLY_ALL = "LOAN_MONTHLY_ALL";
  public static final String COLLECTION_RECORD_ANY = "COLLECTION_RECORD_ANY";
  public static final String COLLECTION_RECORD_ASSIGNED = "COLLECTION_RECORD_ASSIGNED";
  public static final String COLLECTION_VIEW_ALL = "COLLECTION_VIEW_ALL";
  public static final String COLLECTION_VIEW_OWN = "COLLECTION_VIEW_OWN";
  public static final String COLLECTION_REVERSE = "COLLECTION_REVERSE";
  public static final String COLLECTION_REVERSAL_REQUEST = "COLLECTION_REVERSAL_REQUEST";
  public static final String RECEIPT_PRINT = "RECEIPT_PRINT";
  public static final String TOPUP_REQUEST = "TOPUP_REQUEST";
  public static final String TOPUP_APPROVE = "TOPUP_APPROVE";
  public static final String RENEWAL_MANAGE = "RENEWAL_MANAGE";
  public static final String EXPENSE_MANAGE = "EXPENSE_MANAGE";
  public static final String CASH_MANAGE = "CASH_MANAGE";
  public static final String CASH_SELF_VIEW = "CASH_SELF_VIEW";
  public static final String LEDGER_VIEW = "LEDGER_VIEW";
  public static final String REPORT_BUSINESS_VIEW = "REPORT_BUSINESS_VIEW";
  public static final String REPORT_SELF_VIEW = "REPORT_SELF_VIEW";
  public static final String REPORT_EXPORT = "REPORT_EXPORT";
  public static final String AUDIT_VIEW = "AUDIT_VIEW";
  public static final String SETTINGS_MANAGE = "SETTINGS_MANAGE";
  public static final String NOTIFICATION_SELF = "NOTIFICATION_SELF";

  private Permissions() {}
}
