package com.theroyal.customer;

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
import com.theroyal.support.IntegrationTest;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** CUST-* and collector assignment through the API, as an admin. */
class CustomerIT extends IntegrationTest {

  @Autowired AuditLogRepository auditLogs;

  String admin;

  @BeforeEach
  void signInAsAdmin() throws Exception {
    admin = adminToken();
  }

  ResultActions send(MockHttpServletRequestBuilder request, Object body) throws Exception {
    return call(
        request.with(bearer(admin)).contentType(MediaType.APPLICATION_JSON).content(toJson(body)));
  }

  Map<String, Object> newCustomer() {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("fullName", "Sunita  Verma");
    body.put("mobile", "+91 91234 56789");
    body.put("address", "House 4, Nakhas");
    body.put("area", "Chowk");
    body.put("city", "Lucknow");
    body.put("notes", "Pays in the evening");
    return body;
  }

  @Nested
  class Create {

    @Test
    void createsWithReferenceCollectorAndMaskedDocument() throws Exception {
      Employee collector = createEmployee();
      Map<String, Object> body = newCustomer();
      body.put("collectorId", collector.getPublicId().toString());
      body.put("document", Map.of("docType", "AADHAAR", "lastFour", "1234"));

      JsonNode c =
          body(send(post("/api/v1/customers"), body).andExpect(status().isCreated())).get("data");

      assertThat(c.get("customerRef").asText()).matches("TR-C-\\d{5,}");
      assertThat(c.get("fullName").asText()).isEqualTo("Sunita Verma");
      assertThat(c.get("mobile").asText()).isEqualTo("9123456789");
      assertThat(c.get("status").asText()).isEqualTo("ACTIVE");
      assertThat(c.get("joiningDate").asText()).matches("\\d{4}-\\d{2}-\\d{2}");
      assertThat(c.get("collector").get("employeeCode").asText())
          .isEqualTo(collector.getEmployeeCode());

      String id = c.get("publicId").asText();
      call(get("/api/v1/customers/" + id + "/documents").with(bearer(admin)))
          .andExpect(jsonPath("$.data[0].docType").value("AADHAAR"))
          .andExpect(jsonPath("$.data[0].maskedNumber").value("XXXX-XXXX-1234"));
      List<String> actions =
          auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("CUSTOMER", id).stream()
              .map(AuditLog::getAction)
              .toList();
      assertThat(actions)
          .containsExactly("CUSTOMER_CREATED", "CUSTOMER_DOCUMENT_ADDED", "ASSIGNMENT_CHANGED");
    }

    @Test
    void aFullAadhaarNumberCannotBeStored() throws Exception {
      Map<String, Object> body = newCustomer();
      body.put("document", Map.of("docType", "AADHAAR", "lastFour", "123456789012"));
      send(post("/api/v1/customers"), body)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.error.details[0].field").value("document.lastFour"));
      assertThat(
              jdbc.queryForObject(
                  "SELECT count(*) FROM customer_documents WHERE masked_number LIKE '%5678%'",
                  Long.class))
          .isZero();
    }

    @Test
    void validatesRequiredFieldsMobileAndDates() throws Exception {
      Map<String, Object> noCity = newCustomer();
      noCity.remove("city");
      send(post("/api/v1/customers"), noCity)
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.error.details[0].field").value("city"));

      Map<String, Object> badMobile = newCustomer();
      badMobile.put("mobile", "5123456789");
      send(post("/api/v1/customers"), badMobile)
          .andExpect(jsonPath("$.error.details[0].field").value("mobile"));

      Map<String, Object> future = newCustomer();
      future.put("joiningDate", "2999-01-01");
      send(post("/api/v1/customers"), future)
          .andExpect(jsonPath("$.error.details[0].field").value("joiningDate"));

      Map<String, Object> inactiveCollector = newCustomer();
      Employee employee = createEmployee();
      jdbc.update("UPDATE employees SET status = 'INACTIVE' WHERE id = ?", employee.getId());
      inactiveCollector.put("collectorId", employee.getPublicId().toString());
      send(post("/api/v1/customers"), inactiveCollector)
          .andExpect(status().isUnprocessableEntity())
          .andExpect(jsonPath("$.error.code").value("EMPLOYEE_INACTIVE"));
    }
  }

  @Nested
  class Maintain {

    @Test
    void updateNeedsTheCurrentVersion() throws Exception {
      JsonNode c = body(send(post("/api/v1/customers"), newCustomer())).get("data");
      String id = c.get("publicId").asText();
      Map<String, Object> body = newCustomer();
      body.put("version", c.get("version").asLong());
      body.put("joiningDate", c.get("joiningDate").asText());
      body.put("area", "Aminabad");

      send(put("/api/v1/customers/" + id), body)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.data.area").value("Aminabad"));
      send(put("/api/v1/customers/" + id), body)
          .andExpect(status().isConflict())
          .andExpect(jsonPath("$.error.code").value("VERSION_CONFLICT"));
    }

    @Test
    void deactivateAndActivate() throws Exception {
      Customer customer = createCustomer("Asha Devi");
      call(post("/api/v1/customers/" + customer.getPublicId() + "/deactivate").with(bearer(admin)))
          .andExpect(jsonPath("$.data.status").value("INACTIVE"));
      call(post("/api/v1/customers/" + customer.getPublicId() + "/activate").with(bearer(admin)))
          .andExpect(jsonPath("$.data.status").value("ACTIVE"));
    }
  }

  @Nested
  class Search {

    @Test
    void byNameMobileReferenceCollectorAndStatus() throws Exception {
      String marker = "Zq" + unique(6).toLowerCase();
      Customer customer = createCustomer("Kamla " + marker);
      Employee collector = createEmployee();
      assign(collector, customer);

      call(get("/api/v1/customers").param("q", marker.toUpperCase()).with(bearer(admin)))
          .andExpect(jsonPath("$.data.length()").value(1))
          .andExpect(
              jsonPath("$.data[0].collector.employeeCode").value(collector.getEmployeeCode()))
          .andExpect(jsonPath("$.meta.totalElements").value(1));
      call(get("/api/v1/customers").param("q", customer.getCustomerRef()).with(bearer(admin)))
          .andExpect(jsonPath("$.data[0].publicId").value(customer.getPublicId().toString()));
      call(get("/api/v1/customers")
              .param("employeeId", collector.getPublicId().toString())
              .with(bearer(admin)))
          .andExpect(jsonPath("$.data.length()").value(1));
      call(get("/api/v1/customers")
              .param("q", marker)
              .param("status", "INACTIVE")
              .with(bearer(admin)))
          .andExpect(jsonPath("$.data.length()").value(0));
      call(get("/api/v1/customers")
              .param("mobile", "+91 91234 56780")
              .param("q", marker)
              .with(bearer(admin)))
          .andExpect(jsonPath("$.data.length()").value(1));
      // Wildcards are matched literally.
      call(get("/api/v1/customers").param("q", "%" + marker.substring(2)).with(bearer(admin)))
          .andExpect(jsonPath("$.data.length()").value(0));
    }
  }

  @Nested
  class Assignment {

    @Test
    void reassigningKeepsHistoryAndUnassigningEndsIt() throws Exception {
      Customer customer = createCustomer("Asha Devi");
      Employee first = createEmployee();
      Employee second = createEmployee();
      String path = "/api/v1/customers/" + customer.getPublicId() + "/assignment";

      send(post(path), Map.of("employeeId", first.getPublicId().toString()))
          .andExpect(jsonPath("$.data.employee.employeeCode").value(first.getEmployeeCode()));
      send(post(path), Map.of("employeeId", first.getPublicId().toString(), "reason", "again"))
          .andExpect(status().isOk());
      send(
              post(path),
              Map.of("employeeId", second.getPublicId().toString(), "reason", "Route change"))
          .andExpect(jsonPath("$.data.employee.employeeCode").value(second.getEmployeeCode()));

      JsonNode history =
          body(call(
                  get("/api/v1/customers/" + customer.getPublicId() + "/assignment-history")
                      .with(bearer(admin))))
              .get("data");
      assertThat(history).hasSize(2);
      assertThat(history.get(0).get("employee").get("employeeCode").asText())
          .isEqualTo(second.getEmployeeCode());
      assertThat(history.get(0).get("validTo").isNull()).isTrue();
      assertThat(history.get(1).get("validTo").isNull()).isFalse();
      assertThat(history.get(1).get("endReason").asText()).isEqualTo("Route change");

      Map<String, Object> unassign = new LinkedHashMap<>();
      unassign.put("employeeId", null);
      send(post(path), unassign)
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.data").doesNotExist());
      assertThat(
              jdbc.queryForObject(
                  "SELECT count(*) FROM employee_customer_assignments WHERE customer_id = ? AND valid_to IS NULL",
                  Long.class,
                  customer.getId()))
          .isZero();
    }

    @Test
    void theDatabaseAllowsOnlyOneCurrentCollector() {
      // Last statement of the test: the failed INSERT aborts the (rolled-back) transaction.
      Customer customer = createCustomer("Asha Devi");
      Employee first = createEmployee();
      Employee second = createEmployee();
      assign(first, customer);
      org.assertj.core.api.Assertions.assertThatThrownBy(() -> assign(second, customer))
          .rootCause()
          .hasMessageContaining("ux_assignments_current_customer");
    }

    @Test
    void bulkAssign() throws Exception {
      Customer a = createCustomer("Asha Devi");
      Customer b = createCustomer("Mohan Lal");
      Employee collector = createEmployee();
      assign(collector, a);

      send(
              post("/api/v1/assignments/bulk"),
              Map.of(
                  "customerIds",
                  List.of(a.getPublicId(), b.getPublicId(), b.getPublicId()),
                  "employeeId",
                  collector.getPublicId()))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.data.changed").value(1))
          .andExpect(jsonPath("$.data.unchanged").value(1));
      send(
              post("/api/v1/assignments/bulk"),
              Map.of(
                  "customerIds",
                  List.of(java.util.UUID.randomUUID()),
                  "employeeId",
                  collector.getPublicId()))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.error.details[0].field").value("customerIds"));
    }
  }
}
