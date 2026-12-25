package com.theroyal.settings;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.theroyal.audit.entity.AuditLog;
import com.theroyal.audit.repository.AuditLogRepository;
import com.theroyal.settings.service.SettingsService;
import com.theroyal.support.IntegrationTest;
import com.theroyal.user.entity.Role;
import java.time.DayOfWeek;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** SYS-03 settings: typed values, validation, versioning, audit. */
class SettingsIT extends IntegrationTest {

  @Autowired AuditLogRepository auditLogs;
  @Autowired SettingsService settings;

  String admin;

  @BeforeEach
  void signIn() throws Exception {
    admin = adminToken();
  }

  ResultActions putSetting(String key, long version, Object value) throws Exception {
    return call(
        put("/api/v1/settings/" + key)
            .with(bearer(admin))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(Map.of("version", version, "value", value))));
  }

  long version(String key) throws Exception {
    return body(call(get("/api/v1/settings/" + key).with(bearer(admin))))
        .get("data")
        .get("version")
        .asLong();
  }

  @Test
  void seededDefaultsAreReadableAndTyped() throws Exception {
    JsonNode list = body(call(get("/api/v1/settings").with(bearer(admin)))).get("data");
    assertThat(list)
        .extracting(n -> n.get("key").asText())
        .containsExactly("business.profile", "collection.policy", "loan.defaults");

    call(get("/api/v1/settings/loan.defaults").with(bearer(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.value.daily.graceDays").value(3))
        .andExpect(jsonPath("$.data.value.daily.firstDueOffsetDays").value(1))
        .andExpect(jsonPath("$.data.value.daily.collectionDays.length()").value(7))
        .andExpect(jsonPath("$.data.value.weekly.graceDays").value(3))
        .andExpect(jsonPath("$.data.value.monthly.graceDays").value(7))
        .andExpect(jsonPath("$.data.value.monthly.bulletTermDays").value(30));

    assertThat(settings.loanDefaults().daily().collectionDays())
        .containsExactly(DayOfWeek.values());
    assertThat(settings.collectionPolicy().employeeBackdateAllowed()).isFalse();
    assertThat(settings.collectionPolicy().employeeCashTracking()).isTrue();
  }

  @Test
  void updateIsVersionedAndAuditsOnlyTheChange() throws Exception {
    long v = version("business.profile");
    JsonNode updated =
        body(putSetting(
                    "business.profile",
                    v,
                    Map.of(
                        "name", "  The Royal  Finance ",
                        "address", "Aminabad, Lucknow",
                        "receiptFooter", "Thank you"))
                .andExpect(status().isOk()))
            .get("data");
    assertThat(updated.get("value").get("name").asText()).isEqualTo("The Royal Finance");
    assertThat(updated.get("version").asLong()).isEqualTo(v + 1);
    assertThat(settings.businessProfile().address()).isEqualTo("Aminabad, Lucknow");

    List<AuditLog> logs =
        auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("SETTING", "business.profile");
    assertThat(logs).extracting(AuditLog::getAction).containsExactly("SETTING_UPDATED");
    assertThat(logs.get(0).getAfterData())
        .containsOnlyKeys("name", "address", "receiptFooter")
        .containsEntry("name", "The Royal Finance");

    // The same (now stale) version is refused.
    putSetting("business.profile", v, Map.of("name", "Other"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("VERSION_CONFLICT"));
  }

  @Test
  void invalidValuesAreRejectedFieldByField() throws Exception {
    long v = version("loan.defaults");
    ObjectNode value =
        (ObjectNode)
            body(call(get("/api/v1/settings/loan.defaults").with(bearer(admin))))
                .get("data")
                .get("value");
    ((ObjectNode) value.get("daily")).put("graceDays", 91);
    ((ObjectNode) value.get("daily")).putArray("collectionDays");
    putSetting("loan.defaults", v, value)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("value.daily.collectionDays"))
        .andExpect(jsonPath("$.error.details[1].field").value("value.daily.graceDays"));

    putSetting(
            "collection.policy",
            version("collection.policy"),
            Map.of("employeeBackdateAllowed", true, "employeeCashTracking", true, "extra", 1))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("value.extra"));

    putSetting(
            "collection.policy",
            version("collection.policy"),
            Map.of("employeeBackdateAllowed", List.of(1), "employeeCashTracking", true))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("value.employeeBackdateAllowed"));

    putSetting("collection.policy", 0, Map.of("employeeCashTracking", true))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("value.employeeBackdateAllowed"));

    call(get("/api/v1/settings/security.secret").with(bearer(admin)))
        .andExpect(status().isNotFound());
    assertThat(settings.loanDefaults().daily().graceDays()).isEqualTo(3);
  }

  @Test
  void employeesCannotReadOrChangeSettings() throws Exception {
    String employee = tokenFor(createUser(Role.EMPLOYEE, PASSWORD, false), PASSWORD);
    call(get("/api/v1/settings").with(bearer(employee))).andExpect(status().isForbidden());
    call(put("/api/v1/settings/collection.policy")
            .with(bearer(employee))
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                toJson(
                    Map.of(
                        "version",
                        0,
                        "value",
                        Map.of("employeeBackdateAllowed", true, "employeeCashTracking", true)))))
        .andExpect(status().isForbidden());
    assertThat(settings.collectionPolicy().employeeBackdateAllowed()).isFalse();
  }
}
