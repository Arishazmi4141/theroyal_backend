package com.theroyal.report.model;

import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * A complete report: what the screen pages through and what the PDF and Excel files contain, so an
 * export always shows the same figures as the screen.
 *
 * @param from first day covered, or null for an "as of now" report
 * @param to last day covered, or the as-of day
 * @param sortable false for statements whose row order carries meaning (profit and loss)
 * @param totals totals over all rows (not one page), or null
 */
public record Report(
    String type,
    String title,
    LocalDate from,
    LocalDate to,
    List<FilterValue> filters,
    List<SummaryItem> summary,
    List<ReportColumn> columns,
    List<ReportRow> rows,
    ReportRow totals,
    List<String> notes,
    OffsetDateTime generatedAt,
    boolean sortable) {

  public Report {
    filters = List.copyOf(filters);
    summary = List.copyOf(summary);
    columns = List.copyOf(columns);
    rows = List.copyOf(rows);
    notes = List.copyOf(notes);
  }
}
