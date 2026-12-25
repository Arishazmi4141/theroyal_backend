package com.theroyal.scheduler.service;

import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.notification.entity.NotificationType;
import com.theroyal.notification.service.NotificationService;
import com.theroyal.scheduler.dto.JobResult;
import com.theroyal.scheduler.dto.JobRunResponse;
import com.theroyal.scheduler.dto.Mismatch;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The nightly job (docs/03 §4), for the business date it runs on:
 *
 * <ol>
 *   <li>refresh every ACTIVE loan's cached position and installment statuses;
 *   <li>notify the admins (and each loan's collector, for daily loans) of loans that became overdue
 *       or passed their contract end date;
 *   <li>delete idempotency keys older than {@link #KEY_TTL};
 *   <li>run the reconciliation checks; mismatches notify the admins and are audited;
 *   <li>record the run ({@code job_runs}) and audit it.
 * </ol>
 *
 * <p>Running it twice for one date gives the same result: a loan is announced only when its state
 * changes. It never posts money. This class is not transactional itself: the claim, each batch of
 * loans and the final step each run in their own transaction, so one bad loan cannot block the
 * others and a long run never holds locks on all loans at once.
 */
@Service
public class NightlyJob {

  private static final Logger log = LoggerFactory.getLogger(NightlyJob.class);

  /** Loans refreshed per transaction. */
  static final int BATCH = 50;

  /** Idempotency keys are kept this long (docs/06 §4). */
  static final Duration KEY_TTL = Duration.ofDays(7);

  /** Loan numbers named in one notification; the rest are counted. */
  static final int NAMED = 10;

  private final TransactionTemplate tx;
  private final JobRuns runs;
  private final LoanStatusRefresh refresh;
  private final ReconciliationChecks checks;
  private final LoanQueryService loanQueries;
  private final NotificationService notifications;
  private final AuditService audit;
  private final NamedParameterJdbcTemplate jdbc;
  private final BusinessTime time;

  public NightlyJob(
      PlatformTransactionManager transactions,
      JobRuns runs,
      LoanStatusRefresh refresh,
      ReconciliationChecks checks,
      LoanQueryService loanQueries,
      NotificationService notifications,
      AuditService audit,
      NamedParameterJdbcTemplate jdbc,
      BusinessTime time) {
    this.tx = new TransactionTemplate(transactions);
    this.runs = runs;
    this.refresh = refresh;
    this.checks = checks;
    this.loanQueries = loanQueries;
    this.notifications = notifications;
    this.audit = audit;
    this.jdbc = jdbc;
    this.time = time;
  }

  /**
   * Runs the job for today (IST).
   *
   * @param userId the administrator who started it (MANUAL only, else null)
   * @param role that user's role, for the audit entry
   * @throws com.theroyal.common.error.ConflictException {@code JOB_ALREADY_RUNNING}
   */
  public JobRunResponse run(JobTrigger trigger, Long userId, String role) {
    LocalDate day = time.today();
    long runId = tx.execute(s -> runs.claim(day, trigger, userId));
    try {
      List<Long> ids = tx.execute(s -> refresh.activeLoanIds());
      List<LoanStatusRefresh.Change> changes = new ArrayList<>();
      List<Long> failed = new ArrayList<>();
      for (int from = 0; from < ids.size(); from += BATCH) {
        List<Long> batch = ids.subList(from, Math.min(from + BATCH, ids.size()));
        try {
          changes.addAll(tx.execute(s -> refresh.refresh(batch, day)));
        } catch (RuntimeException e) {
          log.warn("Nightly refresh of {} loans failed; retrying them one by one", batch.size(), e);
          for (Long id : batch) {
            try {
              changes.addAll(tx.execute(s -> refresh.refresh(List.of(id), day)));
            } catch (RuntimeException single) {
              log.error("Nightly refresh failed for loan id {}", id, single);
              failed.add(id);
            }
          }
        }
      }
      return tx.execute(
          s -> complete(runId, day, trigger, userId, role, ids.size(), changes, failed));
    } catch (RuntimeException e) {
      log.error("Nightly job failed", e);
      try {
        tx.executeWithoutResult(s -> runs.fail(runId, e));
      } catch (RuntimeException recording) {
        log.error("Could not record the failed nightly run", recording);
      }
      throw e;
    }
  }

  private JobRunResponse complete(
      long runId,
      LocalDate day,
      JobTrigger trigger,
      Long userId,
      String role,
      int checked,
      List<LoanStatusRefresh.Change> changes,
      List<Long> failedIds) {
    List<LoanStatusRefresh.Change> overdue =
        changes.stream().filter(LoanStatusRefresh.Change::becameOverdue).toList();
    List<LoanStatusRefresh.Change> pastMaturity =
        changes.stream().filter(LoanStatusRefresh.Change::becamePastMaturity).toList();
    int sent = notifyAdmins(overdue, pastMaturity) + notifyCollectors(overdue, pastMaturity);

    int keysDeleted =
        jdbc.update(
            "DELETE FROM idempotency_keys WHERE created_at < :before",
            new MapSqlParameterSource("before", Timestamp.from(time.now().minus(KEY_TTL))));

    ReconciliationChecks.Outcome outcome = checks.run();
    if (outcome.mismatchCount() > 0) {
      sent +=
          notifications.notifyAdmins(
              NotificationType.RECONCILIATION,
              "Reconciliation found " + plural(outcome.mismatchCount(), "mismatch", "mismatches"),
              "The nightly check of "
                  + day
                  + " found records that disagree with the books: "
                  + outcome.mismatches().stream()
                      .limit(3)
                      .map(Mismatch::reference)
                      .collect(Collectors.joining(", "))
                  + (outcome.mismatchCount() > 3 ? " …" : "")
                  + ". Nothing was changed; please review.",
              "/admin/finance?tab=reconciliation");
      Map<String, Object> details = new LinkedHashMap<>();
      details.put("businessDate", day.toString());
      details.put("mismatchCount", outcome.mismatchCount());
      details.put(
          "first",
          outcome.mismatches().stream()
              .limit(10)
              .map(m -> m.check() + " " + m.reference())
              .toList());
      audit.record(
          AuditEntry.of(AuditAction.RECONCILIATION_MISMATCH)
              .entity("JOB_RUN", day.toString())
              .after(details)
              .build());
    }

    List<String> failedLoans = List.copyOf(loanQueries.loanNumbers(failedIds).values());
    JobResult result =
        new JobResult(
            outcome.checks(),
            outcome.mismatches(),
            numbers(overdue),
            numbers(pastMaturity),
            failedLoans);
    int changed = (int) changes.stream().filter(LoanStatusRefresh.Change::changed).count();
    JobRuns.Counts counts =
        new JobRuns.Counts(
            checked, changed, failedIds.size(), sent, keysDeleted, outcome.mismatchCount());
    String status = failedIds.isEmpty() ? "SUCCEEDED" : "PARTIAL";
    runs.finish(runId, status, counts, result);

    Map<String, Object> details = new LinkedHashMap<>();
    details.put("businessDate", day.toString());
    details.put("trigger", trigger.name());
    details.put("status", status);
    details.put("loansChecked", checked);
    details.put("loansChanged", changed);
    details.put("loansFailed", failedIds.size());
    details.put("newlyOverdue", overdue.size());
    details.put("newlyPastMaturity", pastMaturity.size());
    details.put("notificationsSent", sent);
    details.put("idempotencyKeysDeleted", keysDeleted);
    details.put("mismatchCount", outcome.mismatchCount());
    audit.record(
        AuditEntry.of(AuditAction.NIGHTLY_JOB_RUN)
            .actor(userId, role)
            .entity("JOB_RUN", day.toString())
            .after(details)
            .build());
    return runs.get(runId);
  }

  // ------------------------------------------------------------------ notifications

  /** One summary per admin, only when something changed. */
  private int notifyAdmins(
      List<LoanStatusRefresh.Change> overdue, List<LoanStatusRefresh.Change> pastMaturity) {
    if (overdue.isEmpty() && pastMaturity.isEmpty()) {
      return 0;
    }
    List<String> title = new ArrayList<>();
    List<String> body = new ArrayList<>();
    if (!overdue.isEmpty()) {
      title.add(plural(overdue.size(), "loan", "loans") + " newly overdue");
      body.add("Overdue (unpaid beyond the grace days): " + named(numbers(overdue)) + ".");
    }
    if (!pastMaturity.isEmpty()) {
      title.add(plural(pastMaturity.size(), "loan", "loans") + " past the end date");
      body.add(
          "Past the contract end date with a balance (still active, collections continue): "
              + named(numbers(pastMaturity))
              + ".");
    }
    return notifications.notifyAdmins(
        NotificationType.OVERDUE,
        String.join(" · ", title),
        String.join(" ", body),
        "/admin/dashboard");
  }

  /** One summary per collector for their daily loans (collectors never see other loan types). */
  private int notifyCollectors(
      List<LoanStatusRefresh.Change> overdue, List<LoanStatusRefresh.Change> pastMaturity) {
    List<Long> ids = new ArrayList<>();
    overdue.forEach(c -> ids.add(c.loanId()));
    pastMaturity.forEach(c -> ids.add(c.loanId()));
    if (ids.isEmpty()) {
      return 0;
    }
    Map<Long, List<String>> byCollector = new LinkedHashMap<>();
    jdbc.query(
        """
        SELECT e.user_id, l.loan_number
          FROM loan_accounts l
          JOIN employee_customer_assignments a
            ON a.customer_id = l.customer_id AND a.valid_to IS NULL
          JOIN employees e ON e.id = a.employee_id
          JOIN users u ON u.id = e.user_id AND u.status = 'ACTIVE'
         WHERE l.id IN (:ids) AND l.loan_type = 'DAILY'
         ORDER BY e.user_id, l.loan_number
        """,
        new MapSqlParameterSource("ids", ids),
        rs -> {
          byCollector
              .computeIfAbsent(rs.getLong("user_id"), k -> new ArrayList<>())
              .add(rs.getString("loan_number"));
        });
    byCollector.forEach((user, loans) ->
        notifications.notifyUser(
            user,
            NotificationType.OVERDUE,
            plural(loans.size(), "of your loans is", "of your loans are") + " now overdue",
            "Please follow up: " + named(loans) + ".",
            "/employee/pending"));
    return byCollector.size();
  }

  private static List<String> numbers(List<LoanStatusRefresh.Change> changes) {
    return changes.stream().map(LoanStatusRefresh.Change::loanNumber).toList();
  }

  /** "DL-1, DL-2 and 3 more". */
  static String named(List<String> loanNumbers) {
    String shown = String.join(", ", loanNumbers.subList(0, Math.min(NAMED, loanNumbers.size())));
    int rest = loanNumbers.size() - NAMED;
    return rest > 0 ? shown + " and " + rest + " more" : shown;
  }

  static String plural(int n, String one, String many) {
    return n + " " + (n == 1 ? one : many);
  }
}
