package com.theroyal.report.dto;

import com.theroyal.common.api.PageMeta;

/** A report page and its paging metadata. */
public record ReportPage(ReportView view, PageMeta meta) {}
