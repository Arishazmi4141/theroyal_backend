package com.theroyal.scheduler.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.theroyal.common.error.ConflictException;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.scheduler.dto.JobResult;
import com.theroyal.scheduler.dto.JobRunResponse;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** The {@code job_runs} table: claiming, finishing and reading runs of the nightly job. */
@Component
public class JobRuns {

  static final String NIGHTLY = "NIGHTLY";

  /** A RUNNING row older than this is a crashed run; the next claim marks it FAILED. */
  static final Duration ABANDONED_AFTER = Duration.ofHours(2);

  /** Counts written when a run finishes. */
  public record Counts(
      int loansChecked,
      int loansChanged,
      int loansFailed,
      int notificationsSent,
      int idempotencyKeysDeleted,
      int mismatchCount) {}

  private static final String SELECT =
      """
      SELECT r.public_id, r.job, r.business_date, r.trigger_type, u.full_name, r.status,
             r.started_at, r.finished_at, r.loans_checked, r.loans_changed, r.loans_failed,
             r.notifications_sent, r.idempotency_keys_deleted, r.mismatch_count,
             r.result::text AS result, r.error
        FROM job_runs r LEFT JOIN users u ON u.id = r.triggered_by
      """;

  private final JdbcTemplate jdbc;
  private final ObjectMapper json;
  private final BusinessTime time;

  public JobRuns(JdbcTemplate jdbc, ObjectMapper json, BusinessTime time) {
    this.jdbc = jdbc;
    this.json = json;
    this.time = time;
  }

  /**
   * Starts a run, or refuses with {@code 409 JOB_ALREADY_RUNNING} while another one is running.
   *
   * @return the run's internal id
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public long claim(LocalDate businessDate, JobTrigger trigger, Long userId) {
    Instant now = time.now();
    jdbc.update(
        "UPDATE job_runs SET status = 'FAILED', finished_at = ?,"
            + " error = 'Abandoned: the run never recorded its end'"
            + " WHERE job = ? AND status = 'RUNNING' AND started_at < ?",
        Timestamp.from(now),
        NIGHTLY,
        Timestamp.from(now.minus(ABANDONED_AFTER)));
    Boolean running =
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM job_runs WHERE job = ? AND status = 'RUNNING')",
            Boolean.class,
            NIGHTLY);
    if (Boolean.TRUE.equals(running)) {
      throw alreadyRunning();
    }
    // The unique index still decides if two claims race past the check above.
    try {
      Long id =
          jdbc.queryForObject(
              "INSERT INTO job_runs (job, business_date, trigger_type, triggered_by, started_at)"
                  + " VALUES (?, ?, ?, ?, ?) RETURNING id",
              Long.class,
              NIGHTLY,
              businessDate,
              trigger.name(),
              trigger == JobTrigger.MANUAL ? userId : null,
              Timestamp.from(now));
      return id;
    } catch (DuplicateKeyException e) {
      throw alreadyRunning();
    }
  }

  private static ConflictException alreadyRunning() {
    return new ConflictException(
        "JOB_ALREADY_RUNNING", "The nightly job is already running. Try again in a few minutes.");
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public void finish(long id, String status, Counts c, JobResult result) {
    jdbc.update(
        """
        UPDATE job_runs
           SET status = ?, finished_at = ?, loans_checked = ?, loans_changed = ?, loans_failed = ?,
               notifications_sent = ?, idempotency_keys_deleted = ?, mismatch_count = ?,
               result = ?::jsonb
         WHERE id = ?
        """,
        status,
        Timestamp.from(time.now()),
        c.loansChecked(),
        c.loansChanged(),
        c.loansFailed(),
        c.notificationsSent(),
        c.idempotencyKeysDeleted(),
        c.mismatchCount(),
        write(result),
        id);
  }

  /** Marks a run FAILED with a short, secret-free reason (the exception type only). */
  @Transactional(propagation = Propagation.MANDATORY)
  public void fail(long id, RuntimeException e) {
    jdbc.update(
        "UPDATE job_runs SET status = 'FAILED', finished_at = ?, error = ?"
            + " WHERE id = ? AND status = 'RUNNING'",
        Timestamp.from(time.now()),
        "Failed: " + e.getClass().getSimpleName() + " (see the server log)",
        id);
  }

  /** True when a run for {@code businessDate} finished (fully or partly). */
  @Transactional(readOnly = true)
  public boolean completedOn(LocalDate businessDate) {
    Boolean done =
        jdbc.queryForObject(
            "SELECT EXISTS (SELECT 1 FROM job_runs WHERE job = ? AND business_date = ?"
                + " AND status IN ('SUCCEEDED', 'PARTIAL'))",
            Boolean.class,
            NIGHTLY,
            businessDate);
    return Boolean.TRUE.equals(done);
  }

  @Transactional(readOnly = true)
  public JobRunResponse get(long id) {
    return jdbc.query(SELECT + " WHERE r.id = ?", this::row, id).getFirst();
  }

  /** The latest run that finished, if any. */
  @Transactional(readOnly = true)
  public Optional<JobRunResponse> latestFinished() {
    return jdbc
        .query(
            SELECT
                + " WHERE r.job = ? AND r.status <> 'RUNNING' ORDER BY r.started_at DESC LIMIT 1",
            this::row,
            NIGHTLY)
        .stream()
        .findFirst();
  }

  /** Runs, newest first. */
  @Transactional(readOnly = true)
  public Page<JobRunResponse> list(Pageable pageable) {
    Long total =
        jdbc.queryForObject("SELECT count(*) FROM job_runs WHERE job = ?", Long.class, NIGHTLY);
    List<JobRunResponse> rows =
        jdbc.query(
            SELECT + " WHERE r.job = ? ORDER BY r.started_at DESC, r.id DESC LIMIT ? OFFSET ?",
            this::row,
            NIGHTLY,
            pageable.getPageSize(),
            pageable.getOffset());
    return new PageImpl<>(rows, pageable, total == null ? 0 : total);
  }

  // ------------------------------------------------------------------ helpers

  private String write(JobResult result) {
    try {
      return json.writeValueAsString(result);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Cannot write the job result", e);
    }
  }

  private JobResult read(String value) {
    if (value == null) {
      return null;
    }
    try {
      return json.readValue(value, JobResult.class);
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Cannot read a stored job result", e);
    }
  }

  private JobRunResponse row(ResultSet rs, int i) throws SQLException {
    return new JobRunResponse(
        rs.getObject("public_id", UUID.class),
        rs.getString("job"),
        rs.getObject("business_date", LocalDate.class),
        rs.getString("trigger_type"),
        rs.getString("full_name"),
        rs.getString("status"),
        instant(rs, "started_at"),
        instant(rs, "finished_at"),
        integer(rs, "loans_checked"),
        integer(rs, "loans_changed"),
        integer(rs, "loans_failed"),
        integer(rs, "notifications_sent"),
        integer(rs, "idempotency_keys_deleted"),
        integer(rs, "mismatch_count"),
        read(rs.getString("result")),
        rs.getString("error"));
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp t = rs.getTimestamp(column);
    return t == null ? null : t.toInstant();
  }

  private static Integer integer(ResultSet rs, String column) throws SQLException {
    return rs.getObject(column, Integer.class);
  }
}
