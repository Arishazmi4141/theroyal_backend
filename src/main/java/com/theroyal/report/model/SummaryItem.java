package com.theroyal.report.model;

/** A headline figure printed above the table. */
public record SummaryItem(String label, Object value, ColumnKind kind) {}
