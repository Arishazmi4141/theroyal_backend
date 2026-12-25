package com.theroyal.report.service;

import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditQueryService;
import com.theroyal.audit.service.AuditService;
import com.theroyal.common.api.PageMeta;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.dashboard.service.Granularity;
import com.theroyal.report.dto.ExportFile;
import com.theroyal.report.dto.ReportPage;
import com.theroyal.report.dto.ReportView;
import com.theroyal.report.model.ExportFormat;
import com.theroyal.report.model.Report;
import com.theroyal.report.model.ReportParams;
import com.theroyal.report.model.ReportRow;
import com.theroyal.report.model.ReportType;
import com.theroyal.report.render.ReportPdfRenderer;
import com.theroyal.report.render.ReportXlsxRenderer;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.security.RateLimiter;
import com.theroyal.security.ScopeGuard;
import com.theroyal.settings.service.SettingsService;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Builds reports (A-25, A-26, E-09..E-12) and their PDF/Excel exports. The screen and the files are
 * built from the same {@link Report}, so they always show the same figures. Exports are limited per
 * user and audited (docs/08 §6–§7).
 */
@Service
public class ReportService {

  /** Most rows a report may hold; narrow the filters beyond this. */
  public static final int MAX_ROWS = 10_000;

  /** Exports per user per minute (docs/08 §6). */
  public static final int EXPORTS_PER_MINUTE = 10;

  /** Rate-limit bucket of a user's exports: this prefix + user id. */
  public static final String EXPORT_LIMIT_KEY = "report-export:";

  public static final int DEFAULT_PAGE_SIZE = 50;
  public static final int MAX_PAGE_SIZE = 100;

  private final CollectionReports collections;
  private final LoanReports loans;
  private final FinanceReports finance;
  private final AuditLogReport auditLog;
  private final ReportPdfRenderer pdf;
  private final ReportXlsxRenderer xlsx;
  private final SettingsService settings;
  private final RateLimiter rateLimiter;
  private final AuditService audit;
  private final ScopeGuard scope;
  private final BusinessTime time;

  public ReportService(
      CollectionReports collections,
      LoanReports loans,
      FinanceReports finance,
      AuditLogReport auditLog,
      ReportPdfRenderer pdf,
      ReportXlsxRenderer xlsx,
      SettingsService settings,
      RateLimiter rateLimiter,
      AuditService audit,
      ScopeGuard scope,
      BusinessTime time) {
    this.collections = collections;
    this.loans = loans;
    this.finance = finance;
    this.auditLog = auditLog;
    this.pdf = pdf;
    this.xlsx = xlsx;
    this.settings = settings;
    this.rateLimiter = rateLimiter;
    this.audit = audit;
    this.scope = scope;
    this.time = time;
  }

  /** The whole business report (all rows, report order). */
  @Transactional(readOnly = true)
  public Report build(ReportType type, ReportParams params) {
    LocalDate today = time.today();
    OffsetDateTime now = time.now().atZone(ReportSupport.IST).toOffsetDateTime();
    Report report =
        switch (type) {
          case COLLECTIONS -> collections.collections(params, today, now);
          case EMPLOYEE_COLLECTIONS -> collections.employeeCollections(params, today, now);
          case CUSTOMER_OUTSTANDING -> loans.customerOutstanding(params, today, now);
          case ACTIVE_LOANS -> loans.activeLoans(params, today, now);
          case CLOSED_LOANS -> loans.closedLoans(params, today, now);
          case OVERDUE_LOANS -> loans.overdueLoans(params, today, now);
          case DISBURSEMENTS -> loans.disbursements(params, today, now);
          case RENEWALS -> loans.renewals(params, today, now);
          case TOPUPS -> loans.topups(params, today, now);
          case PROFIT_LOSS -> finance.profitLoss(params, today, now);
          case CASH_FLOW -> finance.cashFlow(params, today, now);
          case MY_COLLECTIONS -> throw new IllegalArgumentException("use mine()");
        };
    return checked(report);
  }

  /** The caller's own collections for the period of {@code granularity} containing {@code date}. */
  @Transactional(readOnly = true)
  public Report mine(AuthenticatedUser me, Granularity granularity, LocalDate date) {
    OffsetDateTime now = time.now().atZone(ReportSupport.IST).toOffsetDateTime();
    return checked(
        collections.mine(
            me.userId(),
            scope.employeeIdOf(me).orElse(null),
            granularity,
            date,
            time.today(),
            now));
  }

  /** One page of a report, sorted by {@code sort} ({@code column[,asc|desc]}). */
  public ReportPage page(Report report, int page, Integer size, String sort) {
    int pageSize = size == null ? DEFAULT_PAGE_SIZE : size;
    if (page < 0) {
      throw ValidationFailedException.of("page", "must be 0 or more");
    }
    if (pageSize < 1 || pageSize > MAX_PAGE_SIZE) {
      throw ValidationFailedException.of("size", "must be between 1 and " + MAX_PAGE_SIZE);
    }
    List<ReportRow> rows = ReportSorter.sort(report, sort);
    int total = rows.size();
    int fromIndex = (int) Math.min((long) page * pageSize, total);
    int toIndex = Math.min(fromIndex + pageSize, total);
    ReportView view =
        new ReportView(
            report.type(),
            report.title(),
            report.from(),
            report.to(),
            report.filters(),
            report.summary(),
            report.columns(),
            rows.subList(fromIndex, toIndex),
            report.totals(),
            report.notes(),
            report.generatedAt(),
            report.sortable());
    int pages = total == 0 ? 0 : (total + pageSize - 1) / pageSize;
    return new ReportPage(view, new PageMeta(page, pageSize, total, pages));
  }

  /** A business report as a file: rate limited and audited. */
  @Transactional
  public ExportFile export(
      ReportType type,
      ReportParams params,
      ExportFormat format,
      String sort,
      AuthenticatedUser me,
      ClientInfo client) {
    rateLimiter.consume(EXPORT_LIMIT_KEY + me.userId(), EXPORTS_PER_MINUTE);
    return file(build(type, params), format, sort, me, client);
  }

  /** The caller's own collections as a file: rate limited and audited. */
  @Transactional
  public ExportFile exportMine(
      AuthenticatedUser me,
      Granularity granularity,
      LocalDate date,
      ExportFormat format,
      String sort,
      ClientInfo client) {
    rateLimiter.consume(EXPORT_LIMIT_KEY + me.userId(), EXPORTS_PER_MINUTE);
    return file(mine(me, granularity, date), format, sort, me, client);
  }

  /** The audit log as a file (A-27): rate limited and audited like every export. */
  @Transactional
  public ExportFile exportAuditLog(
      AuditQueryService.Filter filter,
      ExportFormat format,
      AuthenticatedUser me,
      ClientInfo client) {
    rateLimiter.consume(EXPORT_LIMIT_KEY + me.userId(), EXPORTS_PER_MINUTE);
    OffsetDateTime now = time.now().atZone(ReportSupport.IST).toOffsetDateTime();
    return file(checked(auditLog.build(filter, time.today(), now)), format, null, me, client);
  }

  private ExportFile file(
      Report built, ExportFormat format, String sort, AuthenticatedUser me, ClientInfo client) {
    Report report = sorted(built, sort);
    byte[] bytes =
        switch (format) {
          case PDF -> pdf.render(report, settings.businessProfile());
          case XLSX -> xlsx.render(report, settings.businessProfile());
        };
    Map<String, Object> after = new LinkedHashMap<>();
    after.put("format", format.name());
    after.put("from", report.from() == null ? null : report.from().toString());
    after.put("to", report.to().toString());
    after.put(
        "filters",
        report.filters().stream()
            .map(f -> f.label() + ": " + f.value())
            .collect(Collectors.toList()));
    after.put("rows", report.rows().size());
    after.put("bytes", bytes.length);
    audit.record(
        AuditEntry.of(AuditAction.EXPORT_GENERATED)
            .actor(me.userId(), me.role())
            .entity("REPORT", report.type())
            .after(after)
            .client(client)
            .build());
    return new ExportFile(fileName(report, format), format.contentType(), bytes);
  }

  private static Report sorted(Report r, String sort) {
    List<ReportRow> rows = ReportSorter.sort(r, sort);
    return rows == r.rows()
        ? r
        : new Report(
            r.type(),
            r.title(),
            r.from(),
            r.to(),
            r.filters(),
            r.summary(),
            r.columns(),
            rows,
            r.totals(),
            r.notes(),
            r.generatedAt(),
            r.sortable());
  }

  /** "collections_2026-12-01_2026-12-07.pdf", or "active-loans_2026-12-07.xlsx" (as of). */
  static String fileName(Report report, ExportFormat format) {
    String dates =
        report.from() == null || report.from().equals(report.to())
            ? report.to().toString()
            : report.from() + "_" + report.to();
    return report.type() + "_" + dates + "." + format.extension();
  }

  private static Report checked(Report report) {
    if (report.rows().size() > MAX_ROWS) {
      throw new BusinessRuleException(
          "REPORT_TOO_LARGE",
          "The report has more than "
              + MAX_ROWS
              + " rows; choose a shorter period or narrower filters");
    }
    return report;
  }
}
