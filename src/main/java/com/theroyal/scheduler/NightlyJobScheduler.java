package com.theroyal.scheduler;

import com.theroyal.common.error.ConflictException;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.scheduler.service.JobRuns;
import com.theroyal.scheduler.service.JobTrigger;
import com.theroyal.scheduler.service.NightlyJob;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Starts the nightly job at 00:05 IST and, after a start-up, catches up if today's run is missing
 * (the server may have been down at 00:05). Only when {@code app.jobs.nightly.enabled=true}: off by
 * default, so tests and local runs never write on their own; production turns it on.
 */
@Configuration
@EnableScheduling
@ConditionalOnProperty(name = "app.jobs.nightly.enabled", havingValue = "true")
public class NightlyJobScheduler {

  private static final Logger log = LoggerFactory.getLogger(NightlyJobScheduler.class);

  private final NightlyJob job;
  private final JobRuns runs;
  private final BusinessTime time;

  public NightlyJobScheduler(NightlyJob job, JobRuns runs, BusinessTime time) {
    this.job = job;
    this.runs = runs;
    this.time = time;
  }

  @Scheduled(cron = "${app.jobs.nightly.cron}", zone = "${app.business-zone}")
  public void nightly() {
    runOnce(JobTrigger.SCHEDULED);
  }

  @EventListener(ApplicationReadyEvent.class)
  public void catchUp() {
    runOnce(JobTrigger.STARTUP);
  }

  /** Runs unless today's run already finished; never lets an error escape the scheduler. */
  private void runOnce(JobTrigger trigger) {
    try {
      if (runs.completedOn(time.today())) {
        log.info("Nightly job for {} already done; {} run skipped", time.today(), trigger);
        return;
      }
      var run = job.run(trigger, null, null);
      log.info(
          "Nightly job {} for {}: {} loans checked, {} changed, {} mismatches",
          run.status(),
          run.businessDate(),
          run.loansChecked(),
          run.loansChanged(),
          run.mismatchCount());
    } catch (ConflictException e) {
      log.info("Nightly job already running; {} run skipped", trigger);
    } catch (RuntimeException e) {
      log.error("Nightly job ({}) failed", trigger, e);
    }
  }
}
