package com.theroyal.user;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.junit.jupiter.api.Assumptions.assumeFalse;

import com.theroyal.support.IntegrationTest;
import com.theroyal.user.bootstrap.AdminBootstrapService;
import com.theroyal.user.entity.Role;
import com.theroyal.user.entity.User;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** First-administrator creation (rolled back like every IT). */
class AdminBootstrapIT extends IntegrationTest {

  @Autowired AdminBootstrapService bootstrap;

  @Test
  void createsOneAdminWhoMustChangeThePassword() {
    assumeFalse(users.existsByRoleCode(Role.ADMIN), "an administrator already exists");

    assertThat(bootstrap.createIfNoAdmin("  IT-Owner ", "Saffron-Gate-31", "The Owner"))
        .contains("it-owner");
    em.flush();
    em.clear();

    User admin = users.findByUsername("it-owner").orElseThrow();
    assertThat(admin.getRole().getCode()).isEqualTo(Role.ADMIN);
    assertThat(admin.isMustChangePassword()).isTrue();
    assertThat(admin.getPasswordHash()).startsWith("{bcrypt}$2");
    assertThat(admin.getFullName()).isEqualTo("The Owner");

    // Second start: nothing happens.
    assertThat(bootstrap.createIfNoAdmin("it-owner2", "Saffron-Gate-31", null)).isEmpty();
  }

  @Test
  void weakPasswordStopsTheStartup() {
    assumeFalse(users.existsByRoleCode(Role.ADMIN), "an administrator already exists");
    assertThatThrownBy(() -> bootstrap.createIfNoAdmin("it-owner", "short", null))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("APP_BOOTSTRAP_ADMIN_PASSWORD")
        .hasMessageNotContaining("short");
  }

  @Test
  void doesNothingWhenAnAdminExists() {
    createUser(Role.ADMIN, "Saffron-Gate-31", false);
    assertThat(bootstrap.createIfNoAdmin("it-owner", "Saffron-Gate-31", null)).isEmpty();
  }
}
