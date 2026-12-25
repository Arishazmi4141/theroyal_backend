package com.theroyal.report.service;

import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.report.model.ColumnKind;
import com.theroyal.report.model.Report;
import com.theroyal.report.model.ReportColumn;
import com.theroyal.report.model.ReportRow;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * Sorts report rows by one column ({@code key} or {@code key,desc}); the columns are the whitelist.
 * Empty cells sort last in both directions; ties keep the report's own order.
 */
final class ReportSorter {

  private ReportSorter() {}

  static List<ReportRow> sort(Report report, String sort) {
    if (sort == null || sort.isBlank()) {
      return report.rows();
    }
    if (!report.sortable()) {
      throw ValidationFailedException.of("sort", "this report has a fixed order");
    }
    String[] parts = sort.split(",", -1);
    String key = parts[0].strip();
    boolean desc = false;
    if (parts.length == 2) {
      String dir = parts[1].strip().toLowerCase(Locale.ROOT);
      if (!dir.equals("asc") && !dir.equals("desc")) {
        throw ValidationFailedException.of("sort", "direction must be asc or desc");
      }
      desc = dir.equals("desc");
    } else if (parts.length > 2) {
      throw ValidationFailedException.of("sort", "use 'column' or 'column,asc|desc'");
    }
    ReportColumn column =
        report.columns().stream()
            .filter(c -> c.key().equals(key))
            .findFirst()
            .orElseThrow(
                () -> ValidationFailedException.of("sort", "unknown column '" + key + "'"));
    Comparator<Object> values = comparator(column.kind());
    Comparator<Object> ordered = desc ? values.reversed() : values;
    List<ReportRow> rows = new ArrayList<>(report.rows());
    rows.sort((a, b) -> compare(a.get(key), b.get(key), ordered));
    return rows;
  }

  private static int compare(Object a, Object b, Comparator<Object> ordered) {
    if (a == null || b == null) {
      return a == null ? (b == null ? 0 : 1) : -1;
    }
    return ordered.compare(a, b);
  }

  @SuppressWarnings("unchecked")
  private static Comparator<Object> comparator(ColumnKind kind) {
    if (kind == ColumnKind.TEXT) {
      return Comparator.comparing(o -> o.toString().toLowerCase(Locale.ROOT));
    }
    if (kind == ColumnKind.COUNT) {
      return Comparator.comparingLong(o -> ((Number) o).longValue());
    }
    return (a, b) -> ((Comparable<Object>) a).compareTo(b);
  }
}
