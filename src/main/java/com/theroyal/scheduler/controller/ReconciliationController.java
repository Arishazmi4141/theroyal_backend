package com.theroyal.scheduler.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.scheduler.dto.JobRunResponse;
import com.theroyal.scheduler.service.JobRuns;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/** The latest reconciliation result (A-23 tab 4, {@code LEDGER_VIEW}). */
@RestController
@RequestMapping("/api/v1/reconciliation")
public class ReconciliationController {

  private final JobRuns runs;

  public ReconciliationController(JobRuns runs) {
    this.runs = runs;
  }

  /** The latest finished nightly run with its checks; {@code data: null} before the first run. */
  @PreAuthorize("hasAuthority('LEDGER_VIEW')")
  @GetMapping("/latest")
  public ApiResponse<JobRunResponse> latest() {
    return ApiResponse.ok(runs.latestFinished().orElse(null));
  }
}
