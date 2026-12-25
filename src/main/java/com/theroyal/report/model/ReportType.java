package com.theroyal.report.model;

import com.theroyal.common.error.NotFoundException;
import java.util.Arrays;

/** The business reports (A-26) by their URL code. */
public enum ReportType {
  COLLECTIONS("collections", "Collections"),
  EMPLOYEE_COLLECTIONS("employee-collections", "Employee collections"),
  CUSTOMER_OUTSTANDING("customer-outstanding", "Customer outstanding"),
  ACTIVE_LOANS("active-loans", "Active loans"),
  CLOSED_LOANS("closed-loans", "Closed loans"),
  OVERDUE_LOANS("overdue-loans", "Overdue loans"),
  DISBURSEMENTS("disbursements", "Disbursements"),
  RENEWALS("renewals", "Renewals"),
  TOPUPS("topups", "Top-ups"),
  PROFIT_LOSS("profit-loss", "Profit and loss"),
  CASH_FLOW("cash-flow", "Cash flow"),
  MY_COLLECTIONS("my-collections", "My collections");

  private final String code;
  private final String title;

  ReportType(String code, String title) {
    this.code = code;
    this.title = title;
  }

  public String code() {
    return code;
  }

  public String title() {
    return title;
  }

  /** A business report by URL code; the caller's own report is not reachable this way. */
  public static ReportType business(String code) {
    return Arrays.stream(values())
        .filter(t -> t != MY_COLLECTIONS && t.code.equals(code))
        .findFirst()
        .orElseThrow(() -> new NotFoundException("Report"));
  }
}
