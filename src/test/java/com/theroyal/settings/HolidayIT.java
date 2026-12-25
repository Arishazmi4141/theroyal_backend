package com.theroyal.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.audit.entity.AuditLog;
import com.theroyal.audit.repository.AuditLogRepository;
import com.theroyal.settings.entity.Holiday;
import com.theroyal.settings.service.HolidayService;
import com.theroyal.support.IntegrationTest;
import com.theroyal.user.entity.Role;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Holiday calendar: future-only changes, duplicates, audit, permissions. */
class HolidayIT extends IntegrationTest {

  @Autowired AuditLogRepository auditLogs;
  @Autowired HolidayService holidays;
  @Autowired Clock clock;

  String admin;
  LocalDate today;

  @BeforeEach
  void signIn() throws Exception {
    admin = adminToken();
    today = LocalDate.now(clock);
  }

  JsonNode add(LocalDate date, String name) throws Exception {
    return body(
        call(
            postJson("/api/v1/holidays", toJson(Map.of("date", date.toString(), "name", name)))
                .bearer(admin)));
  }

  @Test
  void addListRemoveWithAudit() throws Exception {
    LocalDate date = today.plusYears(3).withDayOfYear(10);
    JsonNode created = add(date, "  Test   Festival ").get("data");
    assertThat(created.get("name").asText()).isEqualTo("Test Festival");
    assertThat(created.get("weekday").asText()).isEqualTo(date.getDayOfWeek().name());
    String id = created.get("publicId").asText();

    call(get("/api/v1/holidays")
            .param("from", date.minusDays(1).toString())
            .param("to", date.plusDays(1).toString())
            .with(bearer(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].date").value(date.toString()));
    assertThat(holidays.datesFrom(date)).contains(date);

    // The same date twice is a conflict.
    call(postJson("/api/v1/holidays", toJson(Map.of("date", date.toString(), "name", "Again")))
            .bearer(admin))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("HOLIDAY_EXISTS"));

    call(delete("/api/v1/holidays/" + id).with(bearer(admin))).andExpect(status().isNoContent());
    assertThat(holidays.datesFrom(date)).doesNotContain(date);
    assertThat(
            auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("HOLIDAY", date.toString()).stream()
                .map(AuditLog::getAction))
        .containsExactly("HOLIDAY_ADDED", "HOLIDAY_REMOVED");
  }

  @Test
  void pastDaysCannotBeAddedOrRemoved() throws Exception {
    call(postJson(
                "/api/v1/holidays",
                toJson(Map.of("date", today.minusDays(1).toString(), "name", "Yesterday")))
            .bearer(admin))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("HOLIDAY_IN_PAST"));

    Holiday past = new Holiday(today.minusYears(3), "Old holiday", null);
    em.persist(past);
    call(delete("/api/v1/holidays/" + past.getPublicId()).with(bearer(admin)))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("HOLIDAY_IN_PAST"));
    assertThat(holidays.datesFrom(today.minusYears(3))).contains(today.minusYears(3));
  }

  @Test
  void validation() throws Exception {
    call(postJson(
                "/api/v1/holidays",
                toJson(Map.of("date", today.plusDays(400).toString(), "name", "  ")))
            .bearer(admin))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("name"));
    call(get("/api/v1/holidays")
            .param("from", "2026-01-01")
            .param("to", "2030-01-01")
            .with(bearer(admin)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("to"));
    call(get("/api/v1/holidays").param("from", "01-01-2026").with(bearer(admin)))
        .andExpect(status().isBadRequest());
  }

  @Test
  void employeesCannotManageHolidays() throws Exception {
    String employee = tokenFor(createUser(Role.EMPLOYEE, PASSWORD, false), PASSWORD);
    call(get("/api/v1/holidays").with(bearer(employee))).andExpect(status().isForbidden());
    call(postJson(
                "/api/v1/holidays",
                toJson(Map.of("date", today.plusDays(500).toString(), "name", "X")))
            .bearer(employee))
        .andExpect(status().isForbidden());
  }
}
