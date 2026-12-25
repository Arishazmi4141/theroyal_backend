package com.theroyal.scheduler.dto;

import java.util.List;

/**
 * Details of a finished nightly run, stored with it.
 *
 * @param mismatches the first {@value
 *     com.theroyal.scheduler.service.ReconciliationChecks#MAX_LISTED} mismatches; {@code
 *     JobRunResponse.mismatchCount} has the full count
 * @param failedLoans loans the run could not refresh (their cache keeps the previous values)
 */
public record JobResult(
    List<CheckResult> checks,
    List<Mismatch> mismatches,
    List<String> newlyOverdue,
    List<String> newlyPastMaturity,
    List<String> failedLoans) {}
