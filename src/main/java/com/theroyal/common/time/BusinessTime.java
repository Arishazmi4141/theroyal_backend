package com.theroyal.common.time;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import org.springframework.stereotype.Component;

/** Business date and timestamps derived from the injected (Asia/Kolkata) {@link Clock}. */
@Component
public class BusinessTime {

  private final Clock clock;

  public BusinessTime(Clock clock) {
    this.clock = clock;
  }

  /** Today's business date in IST (a collection at 00:30 IST belongs to the new day). */
  public LocalDate today() {
    return LocalDate.now(clock);
  }

  /** The current instant (stored as TIMESTAMPTZ, UTC). */
  public Instant now() {
    return clock.instant();
  }
}
