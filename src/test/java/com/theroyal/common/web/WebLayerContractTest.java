package com.theroyal.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.equalTo;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.theroyal.common.api.ApiResponse;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.support.WebSliceTest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.math.BigDecimal;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.test.context.support.WithMockUser;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;

/**
 * Contract of the web layer every feature controller inherits: envelopes, error codes, trace ids,
 * money as strings, deny-by-default security and security headers.
 */
@WebMvcTest(controllers = WebLayerContractTest.ProbeController.class)
@Import(WebLayerContractTest.ProbeController.class)
class WebLayerContractTest extends WebSliceTest {

  @Autowired MockMvc mvc;

  record MoneyIn(@NotNull @Positive @Digits(integer = 12, fraction = 2) BigDecimal amount) {}

  @RestController
  static class ProbeController {

    @PostMapping("/api/v1/probe/money")
    ApiResponse<MoneyIn> echo(@Valid @RequestBody MoneyIn body) {
      return ApiResponse.ok(body);
    }

    @GetMapping("/api/v1/probe/rule")
    ApiResponse<Void> rule() {
      throw new BusinessRuleException("LOAN_NOT_ACTIVE", "Loan is not active");
    }

    @GetMapping("/api/v1/probe/missing")
    ApiResponse<Void> missing() {
      throw new NotFoundException("Loan");
    }

    @GetMapping("/api/v1/probe/boom")
    ApiResponse<Void> boom() {
      throw new IllegalStateException("secret-internal-detail jdbc:postgresql://host");
    }

    @GetMapping("/api/v1/probe/admin")
    @PreAuthorize("hasRole('ADMIN')")
    ApiResponse<String> adminOnly() {
      return ApiResponse.ok("ok");
    }

    @PostMapping("/api/v1/probe/idempotent")
    ApiResponse<String> idempotent(@RequestHeader("Idempotency-Key") String key) {
      return ApiResponse.ok(key);
    }
  }

  @Nested
  class Security {

    @Test
    void anonymousRequestGets401Envelope() throws Exception {
      mvc.perform(get("/api/v1/probe/rule"))
          .andExpect(status().isUnauthorized())
          .andExpect(jsonPath("$.success").value(false))
          .andExpect(jsonPath("$.error.code").value("UNAUTHENTICATED"))
          .andExpect(jsonPath("$.traceId").isNotEmpty());
    }

    @Test
    @WithMockUser(roles = "EMPLOYEE")
    void wrongRoleGets403Envelope() throws Exception {
      mvc.perform(get("/api/v1/probe/admin"))
          .andExpect(status().isForbidden())
          .andExpect(jsonPath("$.error.code").value("FORBIDDEN"));
    }

    @Test
    @WithMockUser(roles = "ADMIN")
    void rightRolePasses() throws Exception {
      mvc.perform(get("/api/v1/probe/admin"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.success").value(true))
          .andExpect(jsonPath("$.data").value("ok"))
          .andExpect(jsonPath("$.meta").doesNotExist());
    }

    @Test
    void securityHeadersArePresent() throws Exception {
      mvc.perform(get("/api/v1/probe/rule"))
          .andExpect(header().string("X-Frame-Options", "DENY"))
          .andExpect(header().string("X-Content-Type-Options", "nosniff"))
          .andExpect(header().string("Referrer-Policy", "no-referrer"))
          .andExpect(
              header()
                  .string("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'"));
    }
  }

  @Nested
  @WithMockUser
  class Envelopes {

    @Test
    void moneyRoundTripsAsString() throws Exception {
      mvc.perform(
              post("/api/v1/probe/money")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"amount\":\"1200.50\"}"))
          .andExpect(status().isOk())
          .andExpect(jsonPath("$.data.amount").value("1200.50"));
    }

    @Test
    void moneyAsJsonNumberIsRejectedWithFieldDetail() throws Exception {
      mvc.perform(
              post("/api/v1/probe/money")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"amount\":1200.50}"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.error.code").value("VALIDATION_FAILED"))
          .andExpect(jsonPath("$.error.details[0].field").value("amount"))
          .andExpect(
              jsonPath("$.error.details[0].message")
                  .value("must be a decimal string, e.g. \"1200.50\""));
    }

    @Test
    void beanValidationGivesFieldDetails() throws Exception {
      mvc.perform(
              post("/api/v1/probe/money")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"amount\":\"0.001\"}"))
          .andExpect(status().isBadRequest())
          .andExpect(
              jsonPath("$.error.details[*].field").value(org.hamcrest.Matchers.hasItem("amount")));
    }

    @Test
    void unknownFieldIsRejected() throws Exception {
      mvc.perform(
              post("/api/v1/probe/money")
                  .contentType(MediaType.APPLICATION_JSON)
                  .content("{\"amount\":\"10.00\",\"customerId\":\"5\"}"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.error.details[0].field").value("customerId"));
    }

    @Test
    void businessRuleIs422() throws Exception {
      mvc.perform(get("/api/v1/probe/rule"))
          .andExpect(status().isUnprocessableEntity())
          .andExpect(jsonPath("$.error.code").value("LOAN_NOT_ACTIVE"))
          .andExpect(jsonPath("$.error.message").value("Loan is not active"));
    }

    @Test
    void notFoundIs404() throws Exception {
      mvc.perform(get("/api/v1/probe/missing"))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
    }

    @Test
    void unmappedPathIs404Envelope() throws Exception {
      mvc.perform(get("/api/v1/does-not-exist"))
          .andExpect(status().isNotFound())
          .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
    }

    @Test
    void unexpectedErrorLeaksNothing() throws Exception {
      MvcResult result =
          mvc.perform(get("/api/v1/probe/boom"))
              .andExpect(status().isInternalServerError())
              .andExpect(jsonPath("$.error.code").value("INTERNAL_ERROR"))
              .andReturn();
      String body = result.getResponse().getContentAsString();
      assertThat(body)
          .doesNotContain("secret-internal-detail")
          .doesNotContain("jdbc")
          .doesNotContain("IllegalStateException")
          .doesNotContain("at com.");
    }

    @Test
    void missingIdempotencyKeyIs400() throws Exception {
      mvc.perform(post("/api/v1/probe/idempotent"))
          .andExpect(status().isBadRequest())
          .andExpect(jsonPath("$.error.code").value("MISSING_HEADER"));
    }

    @Test
    void wellFormedRequestIdIsEchoedEverywhere() throws Exception {
      String id = "bff-4f1c2a9e-0001";
      mvc.perform(get("/api/v1/probe/rule").header(RequestIdFilter.HEADER, id))
          .andExpect(header().string(RequestIdFilter.HEADER, id))
          .andExpect(jsonPath("$.traceId").value(id));
    }

    @Test
    void unsafeRequestIdIsReplaced() throws Exception {
      String bad = "x\r\nSet-Cookie: a=b";
      mvc.perform(get("/api/v1/probe/rule").header(RequestIdFilter.HEADER, bad))
          .andExpect(header().string(RequestIdFilter.HEADER, not(equalTo(bad))))
          .andExpect(jsonPath("$.traceId").value(not(equalTo(bad))));
    }
  }
}
