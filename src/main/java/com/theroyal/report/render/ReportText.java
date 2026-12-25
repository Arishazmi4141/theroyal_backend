package com.theroyal.report.render;

import com.theroyal.common.money.Rupees;
import com.theroyal.report.model.ColumnKind;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

/** Cell values as printed text (docs/09 §10): ₹ with Indian grouping, dd-MM-yyyy dates. */
public final class ReportText {

  static final ZoneId IST = ZoneId.of("Asia/Kolkata");
  static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy");
  static final DateTimeFormatter DATE_TIME =
      DateTimeFormatter.ofPattern("dd-MM-yyyy, hh:mm a", Locale.ENGLISH);

  private ReportText() {}

  /** The printed form of a cell; empty for null. */
  public static String format(Object value, ColumnKind kind) {
    if (value == null) {
      return "";
    }
    return switch (kind) {
      case MONEY -> Rupees.format((BigDecimal) value);
      case PERCENT -> ((BigDecimal) value).toPlainString() + "%";
      case COUNT -> count(((Number) value).longValue());
      case DATE -> ((LocalDate) value).format(DATE);
      case DATE_TIME -> ((OffsetDateTime) value).atZoneSameInstant(IST).format(DATE_TIME);
      case TEXT -> value.toString();
    };
  }

  /** "01-12-2026 to 07-12-2026", or "As of 07-12-2026" when there is no start. */
  public static String period(LocalDate from, LocalDate to) {
    return from == null
        ? "As of " + to.format(DATE)
        : from.equals(to) ? to.format(DATE) : from.format(DATE) + " to " + to.format(DATE);
  }

  private static String count(long n) {
    String digits = Rupees.digits(BigDecimal.valueOf(Math.abs(n)));
    String whole = digits.substring(0, digits.indexOf('.'));
    return n < 0 ? "-" + whole : whole;
  }
}
