package com.theroyal.user;

import static org.assertj.core.api.Assertions.assertThat;

import com.theroyal.user.entity.User;
import java.lang.reflect.Constructor;
import java.time.Duration;
import java.time.Instant;
import org.junit.jupiter.api.Test;

class UserLockoutTest {

  static final Instant T0 = Instant.parse("2026-12-07T04:30:00Z");

  static User user() throws Exception {
    Constructor<User> constructor = User.class.getDeclaredConstructor();
    constructor.setAccessible(true);
    return constructor.newInstance();
  }

  @Test
  void fifthFailureLocksForFifteenMinutesAndResetsTheCount() throws Exception {
    User user = user();
    for (int i = 0; i < 4; i++) {
      assertThat(user.registerFailedLogin(T0, 5, Duration.ofMinutes(15))).isFalse();
    }
    assertThat(user.isLockedAt(T0)).isFalse();

    assertThat(user.registerFailedLogin(T0, 5, Duration.ofMinutes(15))).isTrue();

    assertThat(user.isLockedAt(T0.plus(Duration.ofMinutes(14)))).isTrue();
    assertThat(user.isLockedAt(T0.plus(Duration.ofMinutes(15)))).isFalse();
    assertThat(user.getFailedLoginCount()).isZero();
  }

  @Test
  void successClearsFailuresAndLock() throws Exception {
    User user = user();
    user.registerFailedLogin(T0, 5, Duration.ofMinutes(15));
    user.registerSuccessfulLogin(T0);
    assertThat(user.getFailedLoginCount()).isZero();
    assertThat(user.getLockedUntil()).isNull();
    assertThat(user.getLastLoginAt()).isEqualTo(T0);
  }

  @Test
  void passwordChangeClearsTheFlagAndEndsSessions() throws Exception {
    User user = user();
    int before = user.getTokenVersion();
    user.changePassword("{bcrypt}x", T0);
    assertThat(user.isMustChangePassword()).isFalse();
    assertThat(user.getTokenVersion()).isEqualTo(before + 1);
    assertThat(user.getPasswordChangedAt()).isEqualTo(T0);
  }
}
