package com.theroyal.scheduler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.customer.entity.Customer;
import com.theroyal.employee.entity.Employee;
import com.theroyal.scheduler.dto.JobRunResponse;
import com.theroyal.scheduler.service.JobTrigger;
import com.theroyal.scheduler.service.NightlyJob;
import com.theroyal.support.IntegrationTest;
import com.theroyal.user.entity.Role;
import com.theroyal.user.entity.User;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

/**
 * The nightly job (docs/03 §4): cache refresh with "became overdue" notifications, idempotency, key
 * cleanup, reconciliation checks with an injected mismatch, run records, API and guards.
 */
class NightlyJobIT extends IntegrationTest {

  @Autowired NightlyJob job;
  @Autowired Clock clock;

  User adminUser;
  String admin;
  String mine;
  LocalDate today;
  Employee collector;
  Customer customer;

  @BeforeEach
  void setUp() throws Exception {
    adminUser = createUser(Role.ADMIN, PASSWORD, false);
    admin = tokenFor(adminUser, PASSWORD);
    today = LocalDate.now(clock);
    collector = createEmployee();
    customer = createCustomer("Sunita Verma");
    assign(collector, customer);
    mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);
  }

  // ------------------------------------------------------------------ helpers

  /** ₹20,000 → ₹24,000 over 120 days (₹200/day), disbursed {@code daysBack} days ago. */
  String dailyLoan(int daysBack) throws Exception {
    return dailyLoan(customer, daysBack);
  }

  String dailyLoan(Customer borrower, int daysBack) throws Exception {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("customerId", borrower.getPublicId().toString());
    body.put("principal", "20000.00");
    body.put("inputMode", "TOTAL");
    body.put("totalPayable", "24000.00");
    body.put("installmentCount", 120);
    body.put("disbursementMethod", "CASH");
    if (daysBack > 0) {
      body.put("disbursementDate", today.minusDays(daysBack).toString());
      body.put("acknowledgedWarnings", List.of("BACKDATED_DISBURSEMENT"));
    }
    return body(call(post("/api/v1/loans/daily")
                .with(bearer(admin))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(toJson(body)))
            .andExpect(status().isCreated()))
        .at("/data/loanNumber")
        .asText();
  }

  /** Pretends the loan was cached as CURRENT yesterday (as before its installments fell due). */
  void cacheAsCurrent(String loanNo) {
    jdbc.update(
        "UPDATE loan_accounts SET delinquency_state = 'CURRENT', arrears_amount = 0,"
            + " days_past_due = 0, balances_as_of = ? WHERE loan_number = ?",
        today.minusDays(1),
        loanNo);
    jdbc.update(
        "UPDATE loan_installments SET status = 'PENDING' WHERE loan_id ="
            + " (SELECT id FROM loan_accounts WHERE loan_number = ?)",
        loanNo);
    em.clear();
  }

  int notifications(long userId, String type) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM notifications WHERE user_id = ? AND type = ?",
        Integer.class,
        userId,
        type);
  }

  JobRunResponse runNow() {
    JobRunResponse run = job.run(JobTrigger.MANUAL, adminUser.getId(), Role.ADMIN);
    em.clear();
    return run;
  }

  // ------------------------------------------------------------------ tests

  @Test
  void refreshesLoansAnnouncesNewArrearsOnceAndCleansOldKeys() throws Exception {
    String late = dailyLoan(10); // installments due from 9 days ago, nothing paid
    Customer other = createCustomer("Rekha Yadav");
    assign(collector, other);
    String fresh = dailyLoan(other, 0);
    cacheAsCurrent(late);
    UUID oldKey = UUID.randomUUID();
    UUID newKey = UUID.randomUUID();
    for (Object[] k : List.of(new Object[] {oldKey, 8}, new Object[] {newKey, 1})) {
      jdbc.update(
          "INSERT INTO idempotency_keys (key, user_id, endpoint, request_hash, response_status,"
              + " response_body, created_at) VALUES (?, ?, 'POST /test', ?, 201, '{}'::jsonb, ?)",
          k[0],
          adminUser.getId(),
          "0".repeat(64),
          Timestamp.from(Instant.now(clock).minus((Integer) k[1], ChronoUnit.DAYS)));
    }

    JobRunResponse run = runNow();

    assertThat(run.status()).isEqualTo("SUCCEEDED");
    assertThat(run.trigger()).isEqualTo("MANUAL");
    assertThat(run.businessDate()).isEqualTo(today);
    assertThat(run.loansChecked()).isGreaterThanOrEqualTo(2);
    assertThat(run.loansFailed()).isZero();
    assertThat(run.mismatchCount()).isZero();
    assertThat(run.result().newlyOverdue()).containsExactly(late);
    assertThat(run.result().newlyPastMaturity()).isEmpty();
    assertThat(run.result().checks())
        .extracting(c -> c.code())
        .containsExactly(
            "JOURNALS_BALANCED",
            "RECEIVABLE_BY_LOAN",
            "INTEREST_BY_LOAN",
            "LOAN_COLLECTIONS",
            "INSTALLMENT_ALLOCATIONS",
            "WRITE_OFF_BY_LOAN",
            "RECOVERY_BY_LOAN");
    assertThat(run.result().checks()).allMatch(c -> c.passed());
    assertThat(run.idempotencyKeysDeleted()).isGreaterThanOrEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM idempotency_keys WHERE key IN (?, ?)",
                Integer.class,
                oldKey,
                newKey))
        .isEqualTo(1);

    // The late loan's cache is current again: 9 past days unpaid, 6 of them beyond grace (3).
    Map<String, Object> cached =
        jdbc.queryForMap(
            "SELECT delinquency_state, arrears_amount, days_past_due, balances_as_of"
                + " FROM loan_accounts WHERE loan_number = ?",
            late);
    assertThat(cached.get("delinquency_state")).isEqualTo("IN_ARREARS");
    assertThat(cached.get("arrears_amount").toString()).isEqualTo("1800.00");
    assertThat(cached.get("days_past_due")).isEqualTo(9);
    assertThat(cached.get("balances_as_of").toString()).isEqualTo(today.toString());
    Map<String, Object> statuses = new LinkedHashMap<>();
    jdbc.query(
        "SELECT i.status, count(*) AS n FROM loan_installments i JOIN loan_accounts l"
            + " ON l.id = i.loan_id WHERE l.loan_number = ? AND i.due_date < ?"
            + " GROUP BY i.status",
        rs -> {
          statuses.put(rs.getString("status"), rs.getInt("n"));
        },
        late,
        today);
    assertThat(statuses).containsEntry("OVERDUE", 6).containsEntry("MISSED", 3).hasSize(2);
    assertThat(
            jdbc.queryForObject(
                "SELECT delinquency_state FROM loan_accounts WHERE loan_number = ?",
                String.class,
                fresh))
        .isEqualTo("CURRENT");

    // Admin and collector each get one summary naming the late loan only.
    assertThat(notifications(adminUser.getId(), "OVERDUE")).isEqualTo(1);
    assertThat(notifications(collector.getUser().getId(), "OVERDUE")).isEqualTo(1);
    Map<String, Object> notice =
        jdbc.queryForMap(
            "SELECT title, body, link FROM notifications WHERE user_id = ? AND type = 'OVERDUE'",
            collector.getUser().getId());
    assertThat(notice.get("title")).isEqualTo("1 of your loans is now overdue");
    assertThat((String) notice.get("body")).contains(late).doesNotContain(fresh);
    assertThat(notice.get("link")).isEqualTo("/employee/pending");
    assertThat(
            jdbc.queryForObject(
                "SELECT title FROM notifications WHERE user_id = ? AND type = 'OVERDUE'",
                String.class,
                adminUser.getId()))
        .isEqualTo("1 loan newly overdue");

    // Run again the same day: same state, nothing new to announce, nothing changed.
    JobRunResponse again = runNow();
    assertThat(again.status()).isEqualTo("SUCCEEDED");
    assertThat(again.loansChanged()).isZero();
    assertThat(again.result().newlyOverdue()).isEmpty();
    assertThat(notifications(adminUser.getId(), "OVERDUE")).isEqualTo(1);
    assertThat(notifications(collector.getUser().getId(), "OVERDUE")).isEqualTo(1);

    // Each run is recorded and audited.
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM job_runs WHERE business_date = ? AND status = 'SUCCEEDED'"
                    + " AND triggered_by = ?",
                Integer.class,
                today,
                adminUser.getId()))
        .isEqualTo(2);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE action = 'NIGHTLY_JOB_RUN'"
                    + " AND actor_user_id = ?",
                Integer.class,
                adminUser.getId()))
        .isEqualTo(2);
  }

  @Test
  void reportsMismatchesWithoutFixingThem() throws Exception {
    String loanNo = dailyLoan(0);
    long loanId =
        jdbc.queryForObject(
            "SELECT id FROM loan_accounts WHERE loan_number = ?", Long.class, loanNo);
    // A one-sided entry, as a bug might leave it (the deferred balance check never fires here:
    // the test transaction is rolled back, never committed).
    skipCommitChecks = true;
    String journalNo = "JV-TEST-" + unique(6);
    long journalId =
        jdbc.queryForObject(
            "INSERT INTO ledger_journals (journal_no, txn_type, txn_date, narration)"
                + " VALUES (?, 'ADJUSTMENT', ?, 'Injected test entry') RETURNING id",
            Long.class,
            journalNo,
            today);
    jdbc.update(
        "INSERT INTO ledger_entries (journal_id, account_id, loan_id, debit)"
            + " SELECT ?, id, ?, 100.00 FROM ledger_accounts WHERE code = '1200'",
        journalId,
        loanId);

    JobRunResponse run = runNow();

    assertThat(run.status()).isEqualTo("SUCCEEDED");
    assertThat(run.mismatchCount()).isEqualTo(2);
    assertThat(run.result().mismatches())
        .extracting(m -> m.check() + " " + m.reference() + " " + m.expected() + " " + m.actual())
        .containsExactlyInAnyOrder(
            "JOURNALS_BALANCED " + journalNo + " 100.00 0.00",
            "RECEIVABLE_BY_LOAN " + loanNo + " 20000.00 20100.00");
    assertThat(run.result().checks())
        .filteredOn(c -> !c.passed())
        .extracting(c -> c.code())
        .containsExactlyInAnyOrder("JOURNALS_BALANCED", "RECEIVABLE_BY_LOAN");
    // Nothing was changed.
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM ledger_entries WHERE journal_id = ?",
                Integer.class,
                journalId))
        .isEqualTo(1);
    assertThat(notifications(adminUser.getId(), "RECONCILIATION")).isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT link FROM notifications WHERE user_id = ? AND type = 'RECONCILIATION'",
                String.class,
                adminUser.getId()))
        .isEqualTo("/admin/finance?tab=reconciliation");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE action = 'RECONCILIATION_MISMATCH'"
                    + " AND entity_id = ?",
                Integer.class,
                today.toString()))
        .isGreaterThanOrEqualTo(1);

    // The latest result is readable by the admin, not by a collector.
    JsonNode latest =
        body(
            call(get("/api/v1/reconciliation/latest").with(bearer(admin)))
                .andExpect(status().isOk()));
    assertThat(latest.at("/data/mismatchCount").asInt()).isEqualTo(2);
    assertThat(latest.at("/data/result/checks/0/passed").isBoolean()).isTrue();
    assertThat(latest.at("/data/result/mismatches/0/expected").isTextual()).isTrue();
    call(get("/api/v1/reconciliation/latest").with(bearer(mine))).andExpect(status().isForbidden());
  }

  @Test
  void apiRunsOneAtATimeAndRunsAreHistory() throws Exception {
    // Manual run through the API.
    JsonNode ran =
        body(call(post("/api/v1/jobs/nightly/run").with(bearer(admin))).andExpect(status().isOk()));
    assertThat(ran.at("/data/status").asText()).isEqualTo("SUCCEEDED");
    assertThat(ran.at("/data/triggeredByName").asText()).isNotBlank();
    call(post("/api/v1/jobs/nightly/run").with(bearer(mine))).andExpect(status().isForbidden());
    call(get("/api/v1/jobs/nightly/runs").with(bearer(mine))).andExpect(status().isForbidden());
    call(get("/api/v1/jobs/nightly/runs?size=1").with(bearer(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data[0].id").value(ran.at("/data/id").asText()))
        .andExpect(jsonPath("$.meta.size").value(1));

    // A run in progress blocks another one.
    String insertRunning =
        "INSERT INTO job_runs (job, business_date, trigger_type, started_at)"
            + " VALUES ('NIGHTLY', ?, 'SCHEDULED', ?) RETURNING id";
    jdbc.execute("SAVEPOINT running");
    jdbc.queryForObject(insertRunning, Long.class, today, Timestamp.from(Instant.now(clock)));
    call(post("/api/v1/jobs/nightly/run").with(bearer(admin)))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("JOB_ALREADY_RUNNING"));
    jdbc.execute("ROLLBACK TO SAVEPOINT running");

    // A run that never finished (crash) is marked FAILED by the next claim after 2 hours.
    long running =
        jdbc.queryForObject(
            insertRunning,
            Long.class,
            today,
            Timestamp.from(Instant.now(clock).minus(3, ChronoUnit.HOURS)));
    call(post("/api/v1/jobs/nightly/run").with(bearer(admin))).andExpect(status().isOk());
    assertThat(jdbc.queryForMap("SELECT status, error FROM job_runs WHERE id = ?", running))
        .containsEntry("status", "FAILED")
        .containsEntry("error", "Abandoned: the run never recorded its end");

    // A finished run is history.
    long finished =
        jdbc.queryForObject(
            "SELECT id FROM job_runs WHERE public_id = ?::uuid",
            Long.class,
            ran.at("/data/id").asText());
    assertRefused(
        "only a RUNNING run may be finished",
        "UPDATE job_runs SET status = 'FAILED' WHERE id = ?",
        finished);
    assertRefused("append-only", "DELETE FROM job_runs WHERE id = ?", finished);
    assertRefused(
        "ck_job_runs_manual",
        "INSERT INTO job_runs (job, business_date, trigger_type) VALUES ('NIGHTLY', ?, 'MANUAL')",
        today);
  }
}
