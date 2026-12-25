package com.theroyal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.theroyal.support.IntegrationTest;
import com.zaxxer.hikari.HikariDataSource;
import java.util.Arrays;
import java.util.List;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Proves the pooled connection, Flyway on the direct endpoint, all migrations, Hibernate schema
 * validation (the context would not start otherwise) and the public health probe.
 */
class DatabaseBaselineIT extends IntegrationTest {

  @Autowired Flyway flyway;
  @Autowired DataSource dataSource;

  @Test
  void allMigrationsAreAppliedInOrder() {
    assertThat(flyway.info().pending()).isEmpty();
    List<String> applied =
        Arrays.stream(flyway.info().applied())
            .map(MigrationInfo::getVersion)
            .map(String::valueOf)
            .toList();
    assertThat(applied).startsWith("1", "2");
    assertThat(Arrays.stream(flyway.info().applied()).allMatch(m -> m.getState().isApplied()))
        .isTrue();
  }

  @Test
  void requiredExtensionsExist() {
    List<String> extensions = jdbc.queryForList("SELECT extname FROM pg_extension", String.class);
    assertThat(extensions).contains("pgcrypto", "pg_trgm", "citext");
    assertThat(jdbc.queryForObject("SELECT gen_random_uuid() IS NOT NULL", Boolean.class)).isTrue();
  }

  @Test
  void connectionRequiresTls() {
    // Behind Neon's PgBouncer, pg_stat_ssl describes the pooler's internal link, not ours.
    // Our link is protected by sslmode=require (+ channel binding): pgjdbc refuses non-TLS.
    String url = ((HikariDataSource) dataSource).getJdbcUrl();
    assertThat(url).contains("sslmode=require").contains("channelBinding=require");
  }

  @Test
  void numericArithmeticIsExact() {
    // The database must agree with BigDecimal: 0.1 + 0.2 = 0.3 exactly in NUMERIC.
    assertThat(
            jdbc.queryForObject(
                "SELECT (0.10::numeric(14,2) + 0.20::numeric(14,2))::text", String.class))
        .isEqualTo("0.30");
  }

  @Test
  void healthIsUpAndPublic() throws Exception {
    call(get("/actuator/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("UP"))
        .andExpect(
            content()
                .string(org.hamcrest.Matchers.not(org.hamcrest.Matchers.containsString("db"))));
  }

  @Test
  void everythingElseIsClosed() throws Exception {
    call(get("/api/v1/customers"))
        .andExpect(status().isUnauthorized())
        .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"));
  }
}
