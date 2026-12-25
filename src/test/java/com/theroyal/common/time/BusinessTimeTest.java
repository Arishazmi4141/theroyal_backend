package com.theroyal.common.time;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import org.junit.jupiter.api.Test;

class BusinessTimeTest {

  private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

  @Test
  void businessDateFollowsIstNotUtc() {
    // 18:45 UTC on 6 Dec = 00:15 IST on 7 Dec: a collection now belongs to 7 Dec.
    Instant instant = Instant.parse("2026-12-06T18:45:00Z");
    BusinessTime time = new BusinessTime(Clock.fixed(instant, IST));
    assertThat(time.today()).isEqualTo(LocalDate.of(2026, 12, 7));
    assertThat(time.now()).isEqualTo(instant);
  }

  @Test
  void justBeforeIstMidnightIsStillTheSameDay() {
    Instant instant = Instant.parse("2026-12-06T18:29:59Z"); // 23:59:59 IST
    assertThat(new BusinessTime(Clock.fixed(instant, IST)).today())
        .isEqualTo(LocalDate.of(2026, 12, 6));
  }
}
