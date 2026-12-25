package com.theroyal.report.model;

/** A column: {@code key} names the cell in each row and is also the sort key. */
public record ReportColumn(String key, String label, ColumnKind kind) {

  public static ReportColumn text(String key, String label) {
    return new ReportColumn(key, label, ColumnKind.TEXT);
  }

  public static ReportColumn money(String key, String label) {
    return new ReportColumn(key, label, ColumnKind.MONEY);
  }

  public static ReportColumn count(String key, String label) {
    return new ReportColumn(key, label, ColumnKind.COUNT);
  }

  public static ReportColumn percent(String key, String label) {
    return new ReportColumn(key, label, ColumnKind.PERCENT);
  }

  public static ReportColumn date(String key, String label) {
    return new ReportColumn(key, label, ColumnKind.DATE);
  }

  public static ReportColumn dateTime(String key, String label) {
    return new ReportColumn(key, label, ColumnKind.DATE_TIME);
  }
}
