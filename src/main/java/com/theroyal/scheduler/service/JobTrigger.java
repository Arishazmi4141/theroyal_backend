package com.theroyal.scheduler.service;

/** What started a run. */
public enum JobTrigger {
  /** The 00:05 IST schedule. */
  SCHEDULED,
  /** Catch-up at application start when today's run is missing. */
  STARTUP,
  /** An administrator, from the API. */
  MANUAL
}
