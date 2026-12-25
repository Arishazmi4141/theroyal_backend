package com.theroyal.report.service;

import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.report.model.FilterValue;
import com.theroyal.report.model.ReportRow;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** Small helpers shared by the report builders (pure). */
final class ReportSupport {

  static final ZoneId IST = ZoneId.of("Asia/Kolkata");

  /** The SQL expression for a timestamp's business date. */
  static final String IST_DATE = "(%s AT TIME ZONE 'Asia/Kolkata')::date";

  private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy");

  private ReportSupport() {}

  static BigDecimal money(BigDecimal value) {
    return value == null ? BigDecimal.ZERO.setScale(2) : value.setScale(2);
  }

  static BigDecimal money(ResultSet rs, String column) throws SQLException {
    return money(rs.getBigDecimal(column));
  }

  static LocalDate date(ResultSet rs, String column) throws SQLException {
    return rs.getObject(column, LocalDate.class);
  }

  static OffsetDateTime ist(ResultSet rs, String column) throws SQLException {
    OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
    return t == null ? null : t.atZoneSameInstant(IST).toOffsetDateTime();
  }

  static String istDate(String column) {
    return IST_DATE.formatted(column);
  }

  static String label(LoanType type) {
    return switch (type) {
      case DAILY -> "Daily";
      case WEEKLY -> "Weekly";
      case MONTHLY -> "Monthly";
    };
  }

  static String formatDate(LocalDate d) {
    return d.format(DATE);
  }

  /** "ACTIVE_LOANS" → "Active loans", for printed filter values. */
  static String words(String code) {
    String s = code.replace('_', ' ').toLowerCase(Locale.ROOT);
    return Character.toUpperCase(s.charAt(0)) + s.substring(1);
  }

  /** Upper-cases a code and checks it against the allowed values (400 otherwise). */
  static String oneOf(String value, String field, Set<String> allowed) {
    if (value == null || value.isBlank()) {
      return null;
    }
    String v = value.strip().toUpperCase(Locale.ROOT);
    if (!allowed.contains(v)) {
      throw ValidationFailedException.of(field, "unknown value '" + value.strip() + "'");
    }
    return v;
  }

  /** A totals row: the sum of each named money or count column over all rows (nulls skipped). */
  static ReportRow sum(List<ReportRow> rows, String... keys) {
    ReportRow.Builder totals = ReportRow.total();
    for (String key : keys) {
      Object total = null;
      for (ReportRow row : rows) {
        Object v = row.get(key);
        if (v instanceof BigDecimal b) {
          total = total == null ? b : ((BigDecimal) total).add(b);
        } else if (v instanceof Integer n) {
          total = total == null ? n : (Integer) total + n;
        }
      }
      totals.put(key, total);
    }
    return totals.build();
  }

  static void addLoanType(List<FilterValue> filters, LoanType type) {
    if (type != null) {
      filters.add(new FilterValue("Loan type", label(type)));
    }
  }
}
