package com.theroyal.loanproduct;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.audit.entity.AuditLog;
import com.theroyal.audit.repository.AuditLogRepository;
import com.theroyal.support.IntegrationTest;
import com.theroyal.user.entity.Role;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** Loan products (A-29 tab 2): defaults, type rules, versioning, status, permissions. */
class LoanProductIT extends IntegrationTest {

  @Autowired AuditLogRepository auditLogs;

  String admin;

  @BeforeEach
  void signIn() throws Exception {
    admin = adminToken();
  }

  ResultActions create(Map<String, Object> body) throws Exception {
    return call(postJson("/api/v1/loan-products", toJson(body)).bearer(admin));
  }

  static Map<String, Object> daily(String code) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("code", code);
    body.put("name", "Daily 120");
    body.put("loanType", "DAILY");
    body.put("defaultInstallmentCount", 120);
    body.put("defaultRatePercent", "20");
    return body;
  }

  @Test
  void dailyProductTakesDefaultsFromSettings() throws Exception {
    String code = "it-d-" + unique(6).toLowerCase();
    JsonNode p = body(create(daily(code)).andExpect(status().isCreated())).get("data");
    assertThat(p.get("code").asText()).isEqualTo(code.toUpperCase());
    assertThat(p.get("pricingModel").asText()).isEqualTo("FLAT_TOTAL");
    assertThat(p.get("repaymentType").asText()).isEqualTo("INSTALLMENTS");
    assertThat(p.get("graceDays").asInt()).isEqualTo(3);
    assertThat(p.get("collectionDays")).hasSize(7);
    assertThat(p.get("collectionDays").get(0).asText()).isEqualTo("MONDAY");
    assertThat(p.get("defaultRatePercent").asText()).isEqualTo("20.0000");
    assertThat(p.get("status").asText()).isEqualTo("ACTIVE");
    assertThat(
            jdbc.queryForObject(
                "SELECT collection_days FROM loan_products WHERE code = ?",
                String.class,
                code.toUpperCase()))
        .isEqualTo("MON,TUE,WED,THU,FRI,SAT,SUN");
    assertThat(
            auditLogs
                .findByEntityTypeAndEntityIdOrderByIdAsc("LOAN_PRODUCT", code.toUpperCase())
                .stream()
                .map(AuditLog::getAction))
        .containsExactly("LOAN_PRODUCT_CREATED");

    create(daily(code))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("PRODUCT_CODE_EXISTS"));
  }

  @Test
  void monthlyBulletAndWeeklyProducts() throws Exception {
    Map<String, Object> monthly = new LinkedHashMap<>();
    monthly.put("code", "IT-M-" + unique(6));
    monthly.put("name", "Monthly 30 days");
    monthly.put("loanType", "MONTHLY");
    monthly.put("pricingModel", "FIXED_TOTAL");
    monthly.put("repaymentType", "BULLET");
    monthly.put("minPrincipal", "5000.00");
    monthly.put("maxPrincipal", "50000");
    JsonNode m = body(create(monthly).andExpect(status().isCreated())).get("data");
    assertThat(m.get("defaultTermDays").asInt()).isEqualTo(30);
    assertThat(m.get("graceDays").asInt()).isEqualTo(7);
    assertThat(m.get("collectionDays").isNull()).isTrue();
    assertThat(m.get("maxPrincipal").asText()).isEqualTo("50000.00");

    Map<String, Object> weekly = new LinkedHashMap<>();
    weekly.put("code", "IT-W-" + unique(6));
    weekly.put("name", "Weekly 12");
    weekly.put("loanType", "WEEKLY");
    weekly.put("defaultInstallmentCount", 12);
    JsonNode w = body(create(weekly).andExpect(status().isCreated())).get("data");
    assertThat(w.get("pricingModel").asText()).isEqualTo("FLAT_TOTAL");
    assertThat(w.get("graceDays").asInt()).isEqualTo(3);

    call(get("/api/v1/loan-products").param("type", "WEEKLY").with(bearer(admin)))
        .andExpect(status().isOk())
        .andExpect(
            jsonPath("$.data[*].code").value(org.hamcrest.Matchers.hasItem(w.get("code").asText())))
        .andExpect(
            jsonPath("$.data[*].loanType")
                .value(org.hamcrest.Matchers.everyItem(org.hamcrest.Matchers.is("WEEKLY"))));
  }

  @Test
  void typeRulesAreExplainedPerField() throws Exception {
    Map<String, Object> wrong = daily("IT-X-" + unique(6));
    wrong.put("pricingModel", "MONTHLY_RATE");
    wrong.put("repaymentType", "BULLET");
    wrong.put("minPrincipal", "9000");
    wrong.put("maxPrincipal", "1000");
    JsonNode errors =
        body(create(wrong).andExpect(status().isBadRequest())).get("error").get("details");
    assertThat(errors)
        .extracting(e -> e.get("field").asText())
        .containsExactly(
            "pricingModel", "repaymentType", "defaultInstallmentCount", "maxPrincipal");

    Map<String, Object> weekly = daily("IT-X-" + unique(6));
    weekly.put("loanType", "WEEKLY");
    weekly.put("collectionDays", List.of("MONDAY"));
    create(weekly)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("collectionDays"));

    Map<String, Object> monthly = daily("IT-X-" + unique(6));
    monthly.put("loanType", "MONTHLY");
    monthly.remove("defaultRatePercent");
    create(monthly)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("pricingModel"));

    Map<String, Object> badCode = daily("A B");
    create(badCode)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("code"));

    // Rates and money must be JSON strings (D-32).
    Map<String, Object> number = daily("IT-X-" + unique(6));
    number.put("defaultRatePercent", 20.5);
    create(number).andExpect(status().isBadRequest());

    Map<String, Object> cap = daily("IT-X-" + unique(6));
    cap.put("maxInterestPercent", "15");
    create(cap)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("defaultRatePercent"));
  }

  @Test
  void updateAndStatusAreVersionedAndAudited() throws Exception {
    String code = "IT-U-" + unique(6);
    JsonNode p = body(create(daily(code))).get("data");
    String id = p.get("publicId").asText();
    Map<String, Object> update = new LinkedHashMap<>();
    update.put("version", p.get("version").asLong());
    update.put("name", "Daily 100 (Mon–Sat)");
    update.put("pricingModel", "FLAT_TOTAL");
    update.put("repaymentType", "INSTALLMENTS");
    update.put("defaultInstallmentCount", 100);
    update.put("defaultRatePercent", "18.5");
    update.put(
        "collectionDays",
        List.of("SATURDAY", "MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY"));
    update.put("graceDays", 2);
    JsonNode updated =
        body(call(put("/api/v1/loan-products/" + id)
                    .with(bearer(admin))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content(toJson(update)))
                .andExpect(status().isOk()))
            .get("data");
    assertThat(updated.get("collectionDays"))
        .extracting(JsonNode::asText)
        .containsExactly("MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY");
    assertThat(updated.get("defaultRatePercent").asText()).isEqualTo("18.5000");

    // Stale version.
    call(put("/api/v1/loan-products/" + id)
            .with(bearer(admin))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(update)))
        .andExpect(status().isConflict());

    call(post("/api/v1/loan-products/" + id + "/deactivate").with(bearer(admin)))
        .andExpect(jsonPath("$.data.status").value("INACTIVE"));
    call(get("/api/v1/loan-products")
            .param("status", "ACTIVE")
            .param("q", code)
            .with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(0));
    call(post("/api/v1/loan-products/" + id + "/activate").with(bearer(admin)))
        .andExpect(jsonPath("$.data.status").value("ACTIVE"));

    List<AuditLog> logs = auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("LOAN_PRODUCT", code);
    assertThat(logs)
        .extracting(AuditLog::getAction)
        .containsExactly(
            "LOAN_PRODUCT_CREATED",
            "LOAN_PRODUCT_UPDATED",
            "LOAN_PRODUCT_DEACTIVATED",
            "LOAN_PRODUCT_ACTIVATED");
    assertThat(logs.get(1).getAfterData())
        .containsEntry("collectionDays", "MON,TUE,WED,THU,FRI,SAT")
        .containsEntry("graceDays", 2)
        .doesNotContainKey("code");
  }

  @Test
  void employeesCannotSeeOrManageProducts() throws Exception {
    String employee = tokenFor(createUser(Role.EMPLOYEE, PASSWORD, false), PASSWORD);
    call(get("/api/v1/loan-products").with(bearer(employee))).andExpect(status().isForbidden());
    call(postJson("/api/v1/loan-products", toJson(daily("IT-E-" + unique(6)))).bearer(employee))
        .andExpect(status().isForbidden());
  }
}
