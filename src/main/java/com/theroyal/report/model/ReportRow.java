package com.theroyal.report.model;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;

/** One row: cells by column key (a missing or null cell is shown empty). */
public record ReportRow(Map<String, Object> cells, RowStyle style) {

  public ReportRow {
    cells = Collections.unmodifiableMap(new LinkedHashMap<>(cells));
  }

  public static Builder line() {
    return new Builder(RowStyle.LINE);
  }

  public static Builder total() {
    return new Builder(RowStyle.TOTAL);
  }

  public static Builder section() {
    return new Builder(RowStyle.SECTION);
  }

  public Object get(String key) {
    return cells.get(key);
  }

  /** Builds a row in column order; null values are kept as empty cells. */
  public static final class Builder {

    private final Map<String, Object> cells = new LinkedHashMap<>();
    private final RowStyle style;

    private Builder(RowStyle style) {
      this.style = style;
    }

    public Builder put(String key, Object value) {
      cells.put(key, value);
      return this;
    }

    public ReportRow build() {
      return new ReportRow(cells, style);
    }
  }
}
