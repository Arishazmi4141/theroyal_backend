package com.theroyal.auth;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.employee.entity.Employee;
import com.theroyal.employee.repository.EmployeeRepository;
import com.theroyal.support.IntegrationTest;
import com.theroyal.user.entity.Role;
import com.theroyal.user.entity.User;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

/** Sign out other devices, emergency sign-out of everyone, own profile. */
class SessionManagementIT extends IntegrationTest {

  @Autowired EmployeeRepository employees;

  JsonNode signIn(User user) throws Exception {
    return body(call(postJson(
                "/api/v1/auth/login",
                toJson(Map.of("username", user.getUsername(), "password", PASSWORD))))
            .andExpect(status().isOk()))
        .get("data");
  }

  @Test
  void signOutOtherDevicesKeepsOnlyThisOne() throws Exception {
    User user = createUser(Role.EMPLOYEE, PASSWORD, false);
    JsonNode phone = signIn(user);
    JsonNode laptop = signIn(user);

    JsonNode fresh =
        body(call(postJson(
                        "/api/v1/auth/logout-others",
                        toJson(Map.of("refreshToken", laptop.get("refreshToken").asText())))
                    .bearer(laptop.get("accessToken").asText()))
                .andExpect(status().isOk()))
            .get("data");

    call(postJson(
            "/api/v1/auth/refresh",
            toJson(Map.of("refreshToken", phone.get("refreshToken").asText()))))
        .andExpect(status().isUnauthorized());
    call(get("/api/v1/auth/me").with(bearer(phone.get("accessToken").asText())))
        .andExpect(status().isUnauthorized());
    call(get("/api/v1/auth/me").with(bearer(fresh.get("accessToken").asText())))
        .andExpect(status().isOk());
    call(postJson(
            "/api/v1/auth/refresh",
            toJson(Map.of("refreshToken", fresh.get("refreshToken").asText()))))
        .andExpect(status().isOk());
  }

  @Test
  void emergencySignOutEndsEverySession() throws Exception {
    User admin = createUser(Role.ADMIN, PASSWORD, false);
    User employee = createUser(Role.EMPLOYEE, PASSWORD, false);
    String adminAccess = signIn(admin).get("accessToken").asText();
    JsonNode employeeSession = signIn(employee);

    call(post("/api/v1/auth/revoke-all").with(bearer(employeeSession.get("accessToken").asText())))
        .andExpect(status().isForbidden());
    call(post("/api/v1/auth/revoke-all").with(bearer(adminAccess)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.usersSignedOut").isNumber());

    call(get("/api/v1/auth/me").with(bearer(adminAccess))).andExpect(status().isUnauthorized());
    call(get("/api/v1/auth/me").with(bearer(employeeSession.get("accessToken").asText())))
        .andExpect(status().isUnauthorized());
    call(postJson(
            "/api/v1/auth/refresh",
            toJson(Map.of("refreshToken", employeeSession.get("refreshToken").asText()))))
        .andExpect(status().isUnauthorized());
    signIn(employee);
  }

  @Test
  void profileUpdateKeepsTheEmployeeRecordInStep() throws Exception {
    Employee employee = createEmployee();
    String token = tokenFor(users.findById(employee.getUser().getId()).orElseThrow(), PASSWORD);

    call(put("/api/v1/me/profile")
            .with(bearer(token))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(Map.of("fullName", " Ravi  K ", "mobile", "098765 00000"))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.fullName").value("Ravi K"));
    Employee reloaded = employees.findById(employee.getId()).orElseThrow();
    assertThat(reloaded.getFullName()).isEqualTo("Ravi K");
    assertThat(reloaded.getMobile()).isEqualTo("9876500000");

    // Collectors must keep a mobile number.
    call(put("/api/v1/me/profile")
            .with(bearer(token))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(Map.of("fullName", "Ravi K"))))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("mobile"));
  }
}
