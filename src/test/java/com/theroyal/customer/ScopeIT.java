package com.theroyal.customer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.audit.entity.AuditLog;
import com.theroyal.audit.repository.AuditLogRepository;
import com.theroyal.customer.entity.Customer;
import com.theroyal.employee.entity.Employee;
import com.theroyal.support.IntegrationTest;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;

/** Mandatory data-scope tests (docs/04 §5) for customers. */
class ScopeIT extends IntegrationTest {

  @Autowired AuditLogRepository auditLogs;

  Employee alice;
  Employee bob;
  Customer alicesCustomer;
  Customer bobsCustomer;
  String aliceToken;

  @BeforeEach
  void twoCollectorsWithOneCustomerEach() throws Exception {
    alice = createEmployee();
    bob = createEmployee();
    alicesCustomer = createCustomer("Asha Devi");
    bobsCustomer = createCustomer("Mohan Lal");
    assign(alice, alicesCustomer);
    assign(bob, bobsCustomer);
    aliceToken = tokenFor(users.findById(alice.getUser().getId()).orElseThrow(), PASSWORD);
  }

  @Test
  void listShowsOnlyOwnCustomersAndIgnoresInjectedIds() throws Exception {
    JsonNode list =
        body(call(get("/api/v1/me/customers")
                    .param("employeeId", bob.getPublicId().toString())
                    .param("customerId", bobsCustomer.getPublicId().toString())
                    .with(bearer(aliceToken)))
                .andExpect(status().isOk()))
            .get("data");
    assertThat(list).hasSize(1);
    assertThat(list.get(0).get("publicId").asText())
        .isEqualTo(alicesCustomer.getPublicId().toString());
  }

  @Test
  void ownCustomerShowsContactDetailsButNoAdminData() throws Exception {
    JsonNode c =
        body(call(get("/api/v1/me/customers/" + alicesCustomer.getPublicId())
                    .with(bearer(aliceToken)))
                .andExpect(status().isOk()))
            .get("data");
    assertThat(c.get("mobile").asText()).isEqualTo("9123456780");
    assertThat(c.has("notes")).isFalse();
    assertThat(c.has("version")).isFalse();
    assertThat(c.has("joiningDate")).isFalse();
  }

  @Test
  void anotherCollectorsCustomerLooksExactlyLikeAMissingOne() throws Exception {
    JsonNode other =
        body(call(get("/api/v1/me/customers/" + bobsCustomer.getPublicId())
                    .with(bearer(aliceToken)))
                .andExpect(status().isNotFound()))
            .get("error");
    JsonNode missing =
        body(call(get("/api/v1/me/customers/" + UUID.randomUUID()).with(bearer(aliceToken)))
                .andExpect(status().isNotFound()))
            .get("error");
    assertThat(other).isEqualTo(missing);

    // The attempt is audited even though the request failed.
    assertThat(
            auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc(
                "CUSTOMER", bobsCustomer.getPublicId().toString()))
        .extracting(AuditLog::getAction)
        .containsExactly("ACCESS_DENIED_SCOPE");
  }

  @Test
  void afterReassignmentTheOldCollectorLosesAccess() throws Exception {
    String admin = adminToken();
    call(post("/api/v1/customers/" + alicesCustomer.getPublicId() + "/assignment")
            .with(bearer(admin))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(java.util.Map.of("employeeId", bob.getPublicId().toString()))))
        .andExpect(status().isOk());

    call(get("/api/v1/me/customers/" + alicesCustomer.getPublicId()).with(bearer(aliceToken)))
        .andExpect(status().isNotFound());
    String bobToken = tokenFor(users.findById(bob.getUser().getId()).orElseThrow(), PASSWORD);
    call(get("/api/v1/me/customers/" + alicesCustomer.getPublicId()).with(bearer(bobToken)))
        .andExpect(status().isOk());
  }

  @Test
  void employeesCannotUseAdminCustomerEndpoints() throws Exception {
    call(get("/api/v1/customers").with(bearer(aliceToken))).andExpect(status().isForbidden());
    call(get("/api/v1/customers/" + alicesCustomer.getPublicId()).with(bearer(aliceToken)))
        .andExpect(status().isForbidden());
    call(get("/api/v1/customers/" + alicesCustomer.getPublicId() + "/documents")
            .with(bearer(aliceToken)))
        .andExpect(status().isForbidden());
    call(post("/api/v1/customers/" + bobsCustomer.getPublicId() + "/assignment")
            .with(bearer(aliceToken))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(java.util.Map.of("employeeId", alice.getPublicId().toString()))))
        .andExpect(status().isForbidden());
  }

  @Test
  void anAdminWithoutAnEmployeeRecordHasNoAssignedCustomers() throws Exception {
    call(get("/api/v1/me/customers").with(bearer(adminToken())))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.length()").value(0));
  }
}
