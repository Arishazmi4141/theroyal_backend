package com.theroyal.employee;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.audit.entity.AuditLog;
import com.theroyal.audit.repository.AuditLogRepository;
import com.theroyal.customer.entity.Customer;
import com.theroyal.employee.entity.Employee;
import com.theroyal.employee.repository.EmployeeRepository;
import com.theroyal.support.IntegrationTest;
import com.theroyal.user.entity.Role;
import com.theroyal.user.entity.User;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** EMP-01…06 through the API, as an admin. */
class EmployeeIT extends IntegrationTest {

  @Autowired EmployeeRepository employees;
  @Autowired AuditLogRepository auditLogs;

  String admin;

  @BeforeEach
  void signInAsAdmin() throws Exception {
    admin = adminToken();
  }

  Map<String, Object> newEmployee(String username) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("fullName", "  Ravi   Kumar ");
    body.put("mobile", "+91 98765-43210");
    body.put("address", "Aminabad, Lucknow");
    body.put("username", username);
    return body;
  }

  ResultActions postBody(String path, Object body, String token) throws Exception {
    return call(
        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
            .with(bearer(token))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body)));
  }

  JsonNode created(String username) throws Exception {
    return body(postBody("/api/v1/employees", newEmployee(username), admin)
            .andExpect(status().isCreated()))
        .get("data");
  }

  List<String> audit(String type, String id) {
    return auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc(type, id).stream()
        .map(AuditLog::getAction)
        .toList();
  }

  @Nested
  class Create {

    @Test
    void createsLoginAndEmployeeAndShowsThePasswordOnce() throws Exception {
      String username = "IT-Ravi-" + unique(5);
      JsonNode data = created(username);

      JsonNode employee = data.get("employee");
      assertThat(employee.get("employeeCode").asText()).matches("TR-E-\\d{4,}");
      assertThat(employee.get("fullName").asText()).isEqualTo("Ravi Kumar");
      assertThat(employee.get("mobile").asText()).isEqualTo("9876543210");
      assertThat(employee.get("status").asText()).isEqualTo("ACTIVE");
      assertThat(employee.get("mustChangePassword").asBoolean()).isTrue();
      assertThat(data.get("username").asText()).isEqualTo(username.toLowerCase());
      String temporary = data.get("temporaryPassword").asText();
      assertThat(temporary).hasSize(12);

      // The temporary password is not stored: only a BCrypt hash.
      User user = users.findByUsername(username.toLowerCase()).orElseThrow();
      assertThat(user.getPasswordHash()).startsWith("{bcrypt}").doesNotContain(temporary);
      assertThat(user.getRole().getCode()).isEqualTo(Role.EMPLOYEE);

      // GET never returns it again.
      String id = employee.get("publicId").asText();
      String again =
          call(get("/api/v1/employees/" + id).with(bearer(admin)))
              .andReturn()
              .getResponse()
              .getContentAsString();
      assertThat(again).doesNotContain(temporary).doesNotContain("temporaryPassword");

      // The employee can sign in with it, but must change it first.
      String token = tokenFor(user, temporary);
      call(get("/api/v1/me/customers").with(bearer(token)))
          .andExpect(jsonPath("$.error.code").value("PASSWORD_CHANGE_REQUIRED"));

      assertThat(audit("EMPLOYEE", id)).containsExactly("EMPLOYEE_CREATED");
      assertThat(
              auditLogs
                  .findByEntityTypeAndEntityIdOrderByIdAsc("EMPLOYEE", id)
                  .getFirst()
                  .getAfterData())
          .doesNotContainKey("temporaryPassword")
          .doesNotContainValue(temporary);
    }

    @Test
    void rejectsDuplicateUsernameAndBadMobile() throws Exception {
      String username = "it-dup-" + unique(5).toLowerCase();
      created(username);

      postBody("/api/v1/employees", newEmployee(username.toUpperCase()), admin)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.error.details[0].field").value("username"))
          .andExpect(jsonPath("$.error.details[0].message").value("is already taken"));

      Map<String, Object> bad = newEmployee("it-ok-" + unique(5).toLowerCase());
      bad.put("mobile", "12345");
      postBody("/api/v1/employees", bad, admin)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.error.details[0].field").value("mobile"));
    }

    @Test
    void usernameAvailability() throws Exception {
      String username = "it-avail-" + unique(5).toLowerCase();
      call(get("/api/v1/employees/username-available")
              .param("u", " " + username.toUpperCase())
              .with(bearer(admin)))
          .andExpect(jsonPath("$.data.username").value(username))
          .andExpect(jsonPath("$.data.available").value(true));
      created(username);
      call(get("/api/v1/employees/username-available").param("u", username).with(bearer(admin)))
          .andExpect(jsonPath("$.data.available").value(false));
      call(get("/api/v1/employees/username-available").param("u", "a b").with(bearer(admin)))
          .andExpect(jsonPath("$.data.available").value(false));
    }
  }

  @Nested
  class Update {

    @Test
    void updatesWithVersionAndAuditsOnlyChanges() throws Exception {
      JsonNode employee = created("it-upd-" + unique(5).toLowerCase()).get("employee");
      String id = employee.get("publicId").asText();

      Map<String, Object> body = new LinkedHashMap<>();
      body.put("version", employee.get("version").asLong());
      body.put("fullName", "Ravi Kumar");
      body.put("mobile", "9876543210");
      body.put("altMobile", "9000000001");
      body.put("address", "Aminabad, Lucknow");
      body.put("joiningDate", employee.get("joiningDate").asText());
      JsonNode updated =
          body(call(put("/api/v1/employees/" + id)
                      .with(bearer(admin))
                      .contentType(MediaType.APPLICATION_JSON)
                      .content(toJson(body)))
                  .andExpect(status().isOk()))
              .get("data");
      assertThat(updated.get("altMobile").asText()).isEqualTo("9000000001");
      assertThat(updated.get("version").asLong()).isGreaterThan(employee.get("version").asLong());

      AuditLog entry = auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("EMPLOYEE", id).getLast();
      assertThat(entry.getAction()).isEqualTo("EMPLOYEE_UPDATED");
      assertThat(entry.getAfterData()).containsOnlyKeys("altMobile");

      // Same (now stale) version again: conflict.
      call(put("/api/v1/employees/" + id)
              .with(bearer(admin))
              .contentType(MediaType.APPLICATION_JSON)
              .content(toJson(body)))
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.error.code").value("VERSION_CONFLICT"));
    }
  }

  @Nested
  class Lifecycle {

    @Test
    void deactivationEndsSessionsAndActivationRestoresSignIn() throws Exception {
      Employee employee = createEmployee();
      User user = users.findById(employee.getUser().getId()).orElseThrow();
      String token = tokenFor(user, PASSWORD);

      call(post("/api/v1/employees/" + employee.getPublicId() + "/deactivate").with(bearer(admin)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.data.status").value("INACTIVE"));

      call(get("/api/v1/auth/me").with(bearer(token)))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.error.code").value("SESSION_ENDED"));
      call(postJson(
              "/api/v1/auth/login",
              toJson(Map.of("username", user.getUsername(), "password", PASSWORD))))
          .andExpect(status().isUnauthorized());

      call(post("/api/v1/employees/" + employee.getPublicId() + "/activate").with(bearer(admin)))
          .andExpect(jsonPath("$.data.status").value("ACTIVE"));
      assertThat(tokenFor(user, PASSWORD)).isNotBlank();
      assertThat(audit("EMPLOYEE", employee.getPublicId().toString()))
          .containsExactly("EMPLOYEE_DEACTIVATED", "EMPLOYEE_ACTIVATED");
    }

    @Test
    void customersMustBeHandedOverBeforeDeactivation() throws Exception {
      Employee leaving = createEmployee();
      Employee successor = createEmployee();
      Customer first = createCustomer("Asha Devi");
      Customer second = createCustomer("Mohan Lal");
      assign(leaving, first);
      assign(leaving, second);

      call(post("/api/v1/employees/" + leaving.getPublicId() + "/deactivate").with(bearer(admin)))
          .andExpect(status().isUnprocessableEntity())
          .andExpect(jsonPath("$.error.code").value("REASSIGNMENT_REQUIRED"));

      postBody(
              "/api/v1/employees/" + leaving.getPublicId() + "/deactivate",
              Map.of("reassignTo", successor.getPublicId().toString(), "reason", "Left the job"),
              admin)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.data.assignedCustomers").value(0));

      call(get("/api/v1/employees/" + successor.getPublicId() + "/assignments").with(bearer(admin)))
          .andExpect(jsonPath("$.data.length()").value(2));
      // History is kept for the leaver.
      call(get("/api/v1/employees/" + leaving.getPublicId() + "/assignments")
              .param("current", "false")
              .with(bearer(admin)))
          .andExpect(jsonPath("$.data.length()").value(2))
          .andExpect(jsonPath("$.data[0].validTo").isNotEmpty())
          .andExpect(jsonPath("$.data[0].endReason").value("Left the job"));
    }

    @Test
    void cannotHandOverToAnInactiveOrUnknownEmployee() throws Exception {
      Employee leaving = createEmployee();
      assign(leaving, createCustomer("Asha Devi"));
      postBody(
              "/api/v1/employees/" + leaving.getPublicId() + "/deactivate",
              Map.of("reassignTo", UUID.randomUUID().toString()),
              admin)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.error.details[0].field").value("reassignTo"));
      postBody(
              "/api/v1/employees/" + leaving.getPublicId() + "/deactivate",
              Map.of("reassignTo", leaving.getPublicId().toString()),
              admin)
          .andExpect(status().isBadRequest());
    }
  }

  @Nested
  class Passwords {

    @Test
    void adminResetGivesANewTemporaryPasswordAndEndsSessions() throws Exception {
      Employee employee = createEmployee();
      User user = users.findById(employee.getUser().getId()).orElseThrow();
      String oldToken = tokenFor(user, PASSWORD);

      String temporary =
          body(call(post("/api/v1/employees/" + employee.getPublicId() + "/reset-password")
                      .with(bearer(admin)))
                  .andExpect(status().isOk()))
              .get("data")
              .get("temporaryPassword")
              .asText();

      call(get("/api/v1/auth/me").with(bearer(oldToken))).andExpect(status().isUnauthorized());
      call(postJson(
              "/api/v1/auth/login",
              toJson(Map.of("username", user.getUsername(), "password", PASSWORD))))
          .andExpect(status().isUnauthorized());
      String fresh = tokenFor(user, temporary);
      call(get("/api/v1/auth/me").with(bearer(fresh)))
          .andExpect(jsonPath("$.data.mustChangePassword").value(true));
    }

    @Test
    void resetLinkWorksOnceAndANewerLinkCancelsTheOlder() throws Exception {
      Employee employee = createEmployee();
      User user = users.findById(employee.getUser().getId()).orElseThrow();
      String path = "/api/v1/employees/" + employee.getPublicId() + "/reset-link";

      String older = body(call(post(path).with(bearer(admin)))).get("data").get("token").asText();
      String link = body(call(post(path).with(bearer(admin)))).get("data").get("token").asText();

      call(postJson("/api/v1/auth/reset-token/validate", toJson(Map.of("token", older))))
          .andExpect(jsonPath("$.data.valid").value(false));
      call(postJson("/api/v1/auth/reset-token/validate", toJson(Map.of("token", link))))
          .andExpect(jsonPath("$.data.valid").value(true));

      call(postJson(
              "/api/v1/auth/reset-password", toJson(Map.of("token", link, "newPassword", "short"))))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.error.details[0].field").value("newPassword"));
      call(postJson(
              "/api/v1/auth/reset-password",
              toJson(Map.of("token", link, "newPassword", "Mango-Tree-58"))))
          .andExpect(status().isOk());
      call(postJson(
              "/api/v1/auth/reset-password",
              toJson(Map.of("token", link, "newPassword", "Mango-Tree-59"))))
          .andExpect(status().isUnprocessableEntity())
          .andExpect(jsonPath("$.error.code").value("RESET_LINK_INVALID"));

      String token = tokenFor(user, "Mango-Tree-58");
      call(get("/api/v1/auth/me").with(bearer(token)))
          .andExpect(jsonPath("$.data.mustChangePassword").value(false));
    }
  }

  @Nested
  class Listing {

    @Test
    void searchFilterAndCounts() throws Exception {
      Employee employee = createEmployee();
      assign(employee, createCustomer("Asha Devi"));

      call(get("/api/v1/employees")
              .param("q", employee.getEmployeeCode().toLowerCase())
              .with(bearer(admin)))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.data.length()").value(1))
          .andExpect(jsonPath("$.data[0].assignedCustomers").value(1))
          .andExpect(jsonPath("$.meta.totalElements").value(1));
      call(get("/api/v1/employees")
              .param("status", "INACTIVE")
              .param("q", employee.getEmployeeCode())
              .with(bearer(admin)))
          .andExpect(jsonPath("$.data.length()").value(0));
      call(get("/api/v1/employees").param("sort", "password,asc").with(bearer(admin)))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.error.details[0].field").value("sort"));
      call(get("/api/v1/employees").param("size", "500").with(bearer(admin)))
          .andExpect(status().isBadRequest());
    }

    @Test
    void employeesCannotManageEmployees() throws Exception {
      Employee employee = createEmployee();
      String token = tokenFor(users.findById(employee.getUser().getId()).orElseThrow(), PASSWORD);
      call(get("/api/v1/employees").with(bearer(token))).andExpect(status().isForbidden());
      call(post("/api/v1/employees/" + employee.getPublicId() + "/reset-password")
              .with(bearer(token)))
          .andExpect(status().isForbidden());
      postBody("/api/v1/employees", newEmployee("it-x-" + unique(4).toLowerCase()), token)
          .andExpect(status().isForbidden());
    }
  }
}
