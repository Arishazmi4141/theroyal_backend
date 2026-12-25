package com.theroyal.audit.service;

import com.theroyal.audit.dto.AuditLogDetail.FieldChange;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.service.LoanLinks;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.StringJoiner;

/** Summaries, field changes and entity links of audit rows (A-27). Pure functions. */
public final class AuditTexts {

  /** Longest summary. */
  public static final int MAX_SUMMARY = 200;

  private static final int MAX_VALUE = 40;
  private static final int MAX_FIELDS = 4;

  private AuditTexts() {}

  /**
   * "Changed: a, b" when both sides were recorded, else the first scalar values of the recorded
   * side ("amount: 200.00 · method: CASH"). Mobile numbers are masked; null when nothing was
   * recorded.
   */
  public static String summary(Map<String, Object> before, Map<String, Object> after) {
    if (before != null && !before.isEmpty() && after != null && !after.isEmpty()) {
      List<String> changed =
          changes(before, after).stream()
              .filter(FieldChange::changed)
              .map(FieldChange::field)
              .toList();
      return changed.isEmpty() ? "No field changed" : cut("Changed: " + String.join(", ", changed));
    }
    Map<String, Object> side = after != null && !after.isEmpty() ? after : before;
    if (side == null || side.isEmpty()) {
      return null;
    }
    StringJoiner out = new StringJoiner(" · ");
    int n = 0;
    for (Map.Entry<String, Object> e : side.entrySet()) {
      Object v = e.getValue();
      if (v == null || v instanceof Map<?, ?> || v instanceof List<?>) {
        continue;
      }
      out.add(e.getKey() + ": " + value(e.getKey(), v));
      if (++n == MAX_FIELDS) {
        break;
      }
    }
    return n == 0 ? null : cut(out.toString());
  }

  /** Every field of either side (after's order first), flagged when the values differ. */
  public static List<FieldChange> changes(Map<String, Object> before, Map<String, Object> after) {
    Map<String, Object> b = before == null ? Map.of() : before;
    Map<String, Object> a = after == null ? Map.of() : after;
    Set<String> keys = new LinkedHashSet<>(a.keySet());
    keys.addAll(b.keySet());
    List<FieldChange> out = new ArrayList<>();
    for (String k : keys) {
      Object ov = b.get(k);
      Object nv = a.get(k);
      boolean bothSides = before != null && after != null;
      out.add(new FieldChange(k, ov, nv, bothSides && !same(ov, nv)));
    }
    return out;
  }

  /** In-app page of an audited entity (docs/09 §2), or null. */
  public static String link(String entityType, String entityId) {
    if (entityType == null || entityId == null || entityId.isBlank()) {
      return null;
    }
    return switch (entityType) {
      case "LOAN" -> loanLink(entityId);
      case "CUSTOMER" -> "/admin/customers/" + entityId;
      case "EMPLOYEE" -> "/admin/employees/" + entityId;
      case "PAYMENT" -> "/admin/collections/" + entityId;
      case "EXPENSE", "EXPENSE_CATEGORY" -> "/admin/expenses";
      case "CASH_MOVEMENT", "CASH_DISCREPANCY" -> "/admin/cash";
      case "SETTING", "HOLIDAY", "LOAN_PRODUCT" -> "/admin/settings";
      case "REPORT" -> "/admin/reports/" + entityId;
      default -> null;
    };
  }

  /** {@code 9876543210} → {@code XXXXXX3210}. */
  public static String maskMobile(String mobile) {
    if (mobile == null || mobile.length() <= 4) {
      return mobile;
    }
    return "X".repeat(mobile.length() - 4) + mobile.substring(mobile.length() - 4);
  }

  private static String loanLink(String loanNumber) {
    LoanType type =
        loanNumber.startsWith("DL-")
            ? LoanType.DAILY
            : loanNumber.startsWith("WL-")
                ? LoanType.WEEKLY
                : loanNumber.startsWith("ML-") ? LoanType.MONTHLY : null;
    return type == null ? null : LoanLinks.admin(type, loanNumber);
  }

  private static String value(String key, Object v) {
    String s = v instanceof BigDecimal d ? d.toPlainString() : String.valueOf(v);
    if (key.toLowerCase(Locale.ROOT).contains("mobile")) {
      s = maskMobile(s);
    }
    return s.length() > MAX_VALUE ? s.substring(0, MAX_VALUE - 1) + "…" : s;
  }

  /** Numbers compare by value (200 = 200.00), everything else by equals. */
  private static boolean same(Object a, Object b) {
    if (a instanceof Number x && b instanceof Number y) {
      return new BigDecimal(x.toString()).compareTo(new BigDecimal(y.toString())) == 0;
    }
    return Objects.equals(a, b);
  }

  private static String cut(String s) {
    return s.length() > MAX_SUMMARY ? s.substring(0, MAX_SUMMARY - 1) + "…" : s;
  }
}
