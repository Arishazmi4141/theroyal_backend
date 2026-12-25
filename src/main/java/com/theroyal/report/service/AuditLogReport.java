package com.theroyal.report.service;

import com.theroyal.audit.AuditCatalogue;
import com.theroyal.audit.dto.AuditActor;
import com.theroyal.audit.dto.AuditLogItem;
import com.theroyal.audit.service.AuditQueryService;
import com.theroyal.report.model.ColumnKind;
import com.theroyal.report.model.FilterValue;
import com.theroyal.report.model.Report;
import com.theroyal.report.model.ReportColumn;
import com.theroyal.report.model.ReportRow;
import com.theroyal.report.model.SummaryItem;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/**
 * The audit log as a report, for its PDF/Excel export (A-27). Newest first; the rows hold the same
 * text as the screen list (summaries mask mobile numbers), never the full before/after data.
 */
@Component
class AuditLogReport {

  static final String TYPE = "audit-log";

  private final AuditQueryService audit;

  AuditLogReport(AuditQueryService audit) {
    this.audit = audit;
  }

  Report build(AuditQueryService.Filter f, LocalDate today, OffsetDateTime now) {
    List<AuditLogItem> items = audit.all(f, ReportService.MAX_ROWS);
    List<ReportRow> rows = new ArrayList<>();
    for (AuditLogItem i : items) {
      AuditActor a = i.actor();
      rows.add(
          ReportRow.line()
              .put("at", i.at().atZone(ReportSupport.IST).toOffsetDateTime())
              .put("actor", actorName(a))
              .put("role", a == null ? null : a.role())
              .put("action", i.actionLabel())
              .put("entity", entity(i))
              .put("summary", i.summary())
              .put("ip", i.ip())
              .build());
    }
    return new Report(
        TYPE,
        "Audit log",
        f.from(),
        f.to() == null ? today : f.to(),
        filters(f),
        List.of(new SummaryItem("Entries", items.size(), ColumnKind.COUNT)),
        List.of(
            ReportColumn.dateTime("at", "Time"),
            ReportColumn.text("actor", "Actor"),
            ReportColumn.text("role", "Role"),
            ReportColumn.text("action", "Action"),
            ReportColumn.text("entity", "Entity"),
            ReportColumn.text("summary", "Summary"),
            ReportColumn.text("ip", "IP")),
        rows,
        null,
        List.of(
            "Newest first. Mobile numbers are masked; the full recorded data is shown on screen"
                + " only."),
        now,
        false);
  }

  private static String actorName(AuditActor a) {
    if (a == null) {
      return "System";
    }
    if (a.name() != null) {
      return a.username() == null ? a.name() : a.name() + " (" + a.username() + ")";
    }
    return a.username() == null ? "Unknown user" : a.username();
  }

  private static String entity(AuditLogItem i) {
    if (i.entityType() == null) {
      return null;
    }
    return i.entityId() == null ? i.entityType() : i.entityType() + " " + i.entityId();
  }

  private static List<FilterValue> filters(AuditQueryService.Filter f) {
    List<FilterValue> out = new ArrayList<>();
    if (f.actor() != null) {
      out.add(new FilterValue("Actor", f.actor().toString()));
    }
    if (f.actorRole() != null) {
      out.add(new FilterValue("Role", f.actorRole()));
    }
    if (f.actions() != null && !f.actions().isEmpty()) {
      out.add(
          new FilterValue(
              "Actions",
              String.join(", ", f.actions().stream().map(AuditCatalogue::label).toList())));
    }
    if (f.entityType() != null) {
      out.add(new FilterValue("Entity type", f.entityType()));
    }
    if (f.entityId() != null) {
      out.add(new FilterValue("Entity", f.entityId()));
    }
    if (f.q() != null && !f.q().isBlank()) {
      out.add(new FilterValue("Search", f.q().strip()));
    }
    return out;
  }
}
