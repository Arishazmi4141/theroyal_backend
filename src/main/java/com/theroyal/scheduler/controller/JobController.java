package com.theroyal.scheduler.controller;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.api.Paging;
import com.theroyal.scheduler.dto.JobRunResponse;
import com.theroyal.scheduler.service.JobRuns;
import com.theroyal.scheduler.service.JobTrigger;
import com.theroyal.scheduler.service.NightlyJob;
import com.theroyal.security.AuthenticatedUser;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Sort;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** The nightly job (docs/03 §4): run history and a manual run (admin, {@code SETTINGS_MANAGE}). */
@RestController
@RequestMapping("/api/v1/jobs/nightly")
public class JobController {

  private static final String MANAGE = "hasAuthority('SETTINGS_MANAGE')";

  private final NightlyJob job;
  private final JobRuns runs;

  public JobController(NightlyJob job, JobRuns runs) {
    this.job = job;
    this.runs = runs;
  }

  /** Runs the job now for today; it is idempotent, so running it again is safe. */
  @PreAuthorize(MANAGE)
  @PostMapping("/run")
  public ApiResponse<JobRunResponse> run(@AuthenticationPrincipal AuthenticatedUser me) {
    return ApiResponse.ok(job.run(JobTrigger.MANUAL, me.userId(), me.role()));
  }

  @PreAuthorize(MANAGE)
  @GetMapping("/runs")
  public ApiResponse<List<JobRunResponse>> runs(
      @RequestParam(required = false) Integer page, @RequestParam(required = false) Integer size) {
    return ApiResponse.page(runs.list(Paging.of(page, size, null, Map.of(), Sort.unsorted())));
  }
}
