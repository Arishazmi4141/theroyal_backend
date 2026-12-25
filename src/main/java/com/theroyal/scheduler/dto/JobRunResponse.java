package com.theroyal.scheduler.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A run of the nightly job (docs/03 §4).
 *
 * @param status RUNNING, SUCCEEDED, PARTIAL (some loans could not be refreshed) or FAILED
 * @param result null while running or when the run failed before its checks
 */
public record JobRunResponse(
    UUID id,
    String job,
    LocalDate businessDate,
    String trigger,
    String triggeredByName,
    String status,
    Instant startedAt,
    Instant finishedAt,
    Integer loansChecked,
    Integer loansChanged,
    Integer loansFailed,
    Integer notificationsSent,
    Integer idempotencyKeysDeleted,
    Integer mismatchCount,
    JobResult result,
    String error) {}
