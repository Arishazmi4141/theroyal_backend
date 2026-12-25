package com.theroyal.report.dto;

import com.theroyal.report.model.FilterValue;
import com.theroyal.report.model.ReportColumn;
import com.theroyal.report.model.ReportRow;
import com.theroyal.report.model.SummaryItem;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * One page of a report for the screen; {@code totals} and {@code summary} cover all rows. Cell
 * values follow the column kind: amounts and percentages as strings, dates {@code yyyy-MM-dd}.
 */
public record ReportView(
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
    boolean sortable) {}
