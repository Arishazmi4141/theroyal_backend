package com.theroyal.loan;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.audit.entity.AuditLog;
import com.theroyal.audit.repository.AuditLogRepository;
import com.theroyal.customer.entity.Customer;
import com.theroyal.employee.entity.Employee;
import com.theroyal.settings.entity.Holiday;
import com.theroyal.support.IntegrationTest;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/** A-13/A-16: weekly and monthly loans, admin only (spec §4.3, §4.4; TV-22..TV-25 via the API). */
class TermLoanIT extends IntegrationTest {

  @Autowired AuditLogRepository auditLogs;
  @Autowired Clock clock;

  String admin;
  LocalDate today;
  Customer customer;

  @BeforeEach
  void setUp() throws Exception {
    admin = adminToken();
    today = LocalDate.now(clock);
    customer = createCustomer("Mohan Lal");
  }

  // ------------------------------------------------------------------ helpers

  Map<String, Object> weekly(LocalDate firstDue) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("customerId", customer.getPublicId().toString());
    body.put("principal", "10000.00");
    body.put("inputMode", "TOTAL");
    body.put("totalPayable", "12000.00");
    body.put("installmentCount", 12);
    body.put("firstDueDate", firstDue.toString());
    body.put("disbursementMethod", "CASH");
    return body;
  }

  Map<String, Object> monthly(String model) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("customerId", customer.getPublicId().toString());
    body.put("principal", "10000.00");
    body.put("pricingModel", model);
    body.put("disbursementMethod", "CASH");
    return body;
  }

  ResultActions preview(String type, Map<String, Object> body) throws Exception {
    return call(postJson("/api/v1/loans/" + type + "/preview", toJson(body)).bearer(admin));
  }

  ResultActions create(String type, Map<String, Object> body, UUID key) throws Exception {
    return call(
        post("/api/v1/loans/" + type)
            .with(bearer(admin))
            .header("Idempotency-Key", key.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body)));
  }

  JsonNode created(String type, Map<String, Object> body) throws Exception {
    return body(create(type, body, UUID.randomUUID()).andExpect(status().isCreated())).get("data");
  }

  JsonNode previewed(String type, Map<String, Object> body) throws Exception {
    return body(preview(type, body).andExpect(status().isOk())).get("data");
  }

  JsonNode collect(String loanNo, String amount, LocalDate paymentDate) throws Exception {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("loanNumber", loanNo);
    body.put("amount", amount);
    body.put("method", "CASH");
    if (paymentDate != null) {
      body.put("paymentDate", paymentDate.toString());
      body.put("backdateReason", "Paid at the shop, entered later");
    }
    return body(call(post("/api/v1/collections")
                .with(bearer(admin))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(toJson(body)))
            .andExpect(status().isCreated()))
        .get("data");
  }

  void expectFieldError(ResultActions result, String field) throws Exception {
    JsonNode details = body(result.andExpect(status().isBadRequest())).get("error").get("details");
    assertThat(details).extracting(d -> d.get("field").asText()).contains(field);
  }

  // ------------------------------------------------------------------ weekly

  @Test
  void weeklyPreviewShowsHolidayShiftsAndCreateDisbursesOnce() throws Exception {
    LocalDate firstDue = today.plusDays(7);
    LocalDate holiday = firstDue.plusWeeks(3);
    em.persist(new Holiday(holiday, "Test festival", null));

    JsonNode p = previewed("weekly", weekly(firstDue));
    assertThat(p.get("loanType").asText()).isEqualTo("WEEKLY");
    assertThat(p.get("pricingModel").asText()).isEqualTo("FLAT_TOTAL");
    assertThat(p.get("repaymentType").asText()).isEqualTo("INSTALLMENTS");
    assertThat(p.get("interest").asText()).isEqualTo("2000.00");
    assertThat(p.get("installmentAmount").asText()).isEqualTo("1000.00");
    assertThat(p.get("graceDays").asInt()).isEqualTo(3);
    JsonNode schedule = p.get("schedule");
    assertThat(schedule).hasSize(12);
    // TV-25: the 4th due date moves off the holiday; the 5th keeps the weekly anchor.
    assertThat(schedule.get(3).get("dueDate").asText()).isEqualTo(holiday.plusDays(1).toString());
    assertThat(schedule.get(4).get("dueDate").asText()).isEqualTo(firstDue.plusWeeks(4).toString());
    assertThat(p.get("dueDateShifts")).hasSize(1);
    assertThat(p.at("/dueDateShifts/0/seq").asInt()).isEqualTo(4);
    assertThat(p.at("/dueDateShifts/0/regularDate").asText()).isEqualTo(holiday.toString());
    assertThat(p.get("expectedEndDate").asText()).isEqualTo(firstDue.plusWeeks(11).toString());
    assertThat(p.get("warnings")).isEmpty();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM loan_accounts", Long.class)).isZero();

    UUID key = UUID.randomUUID();
    JsonNode loan =
        body(create("weekly", weekly(firstDue), key)
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "false")))
            .get("data");
    String loanNo = loan.get("loanNumber").asText();
    assertThat(loanNo).matches("WL-" + today.getYear() + "-\\d{5}");
    assertThat(loan.get("loanType").asText()).isEqualTo("WEEKLY");
    assertThat(loan.get("inputMode").asText()).isEqualTo("TOTAL");
    assertThat(loan.get("repaymentType").asText()).isEqualTo("INSTALLMENTS");
    assertThat(loan.get("collectionDays").isNull()).isTrue();
    assertThat(loan.get("collector").isNull()).isTrue();
    assertThat(loan.at("/balances/totalOutstanding").asText()).isEqualTo("12000.00");
    // On time, the projection equals the contract end even with the holiday (spec §6.5).
    assertThat(loan.at("/balances/projectedCompletionDate").asText())
        .isEqualTo(loan.get("expectedEndDate").asText());
    assertThat(
            jdbc.queryForList(
                "SELECT a.code || ':' || e.debit || ':' || e.credit FROM ledger_entries e"
                    + " JOIN ledger_accounts a ON a.id = e.account_id"
                    + " JOIN ledger_journals j ON j.id = e.journal_id"
                    + " JOIN loan_accounts l ON l.id = j.loan_id WHERE l.loan_number = ?"
                    + " ORDER BY e.id",
                String.class,
                loanNo))
        .containsExactly("1200:10000.00:0.00", "1000:0.00:10000.00");
    assertThat(
            auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("LOAN", loanNo).stream()
                .map(AuditLog::getAction))
        .containsExactly("LOAN_CREATED");

    create("weekly", weekly(firstDue), key)
        .andExpect(status().isCreated())
        .andExpect(header().string("Idempotent-Replayed", "true"))
        .andExpect(jsonPath("$.data.loanNumber").value(loanNo));
    assertThat(jdbc.queryForObject("SELECT count(*) FROM loan_accounts", Long.class)).isEqualTo(1);
    call(get("/api/v1/loans").param("type", "WEEKLY").with(bearer(admin)))
        .andExpect(jsonPath("$.meta.totalElements").value(1));
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }

  @Test
  void weeklyTermsAreValidated() throws Exception {
    LocalDate firstDue = today.plusDays(7);
    Map<String, Object> noFirstDue = weekly(firstDue);
    noFirstDue.remove("firstDueDate");
    expectFieldError(preview("weekly", noFirstDue), "firstDueDate");

    Map<String, Object> early = weekly(today.minusDays(1));
    expectFieldError(preview("weekly", early), "firstDueDate");

    Map<String, Object> rate = weekly(firstDue);
    rate.remove("totalPayable");
    rate.put("inputMode", "RATE");
    expectFieldError(preview("weekly", rate), "ratePercent");
    rate.put("ratePercent", "20");
    rate.put("installmentCount", 10);
    JsonNode p = previewed("weekly", rate);
    assertThat(p.get("totalPayable").asText()).isEqualTo("12000.00");
    assertThat(p.get("installmentAmount").asText()).isEqualTo("1200.00");
    assertThat(new BigDecimal(p.get("ratePercent").asText())).isEqualByComparingTo("20");

    Map<String, Object> daily = new LinkedHashMap<>();
    daily.put("code", "IT-D-" + unique(6));
    daily.put("name", "Daily 120");
    daily.put("loanType", "DAILY");
    daily.put("defaultInstallmentCount", 120);
    String code =
        body(call(postJson("/api/v1/loan-products", toJson(daily)).bearer(admin)))
            .at("/data/code")
            .asText();
    Map<String, Object> wrongProduct = weekly(firstDue);
    wrongProduct.put("productCode", code);
    expectFieldError(preview("weekly", wrongProduct), "productCode");
  }

  // ------------------------------------------------------------------ monthly

  @Test
  void tv22MonthlyBulletIsCollectedPrincipalFirstAndNeverExtendsWeekly() throws Exception {
    Map<String, Object> body = monthly("FIXED_TOTAL");
    body.put("totalPayable", "12000.00");
    body.put("disbursementDate", today.minusDays(35).toString());
    body.put("acknowledgedWarnings", List.of("BACKDATED_DISBURSEMENT"));

    JsonNode p = previewed("monthly", body);
    assertThat(p.get("repaymentType").asText()).isEqualTo("BULLET");
    assertThat(p.get("termDays").asInt()).isEqualTo(30);
    assertThat(p.get("graceDays").asInt()).isEqualTo(7);
    assertThat(p.get("schedule")).hasSize(1);
    assertThat(p.get("expectedEndDate").asText()).isEqualTo(today.minusDays(5).toString());
    assertThat(p.get("warnings"))
        .extracting(w -> w.get("code").asText())
        .containsExactly("BACKDATED_DISBURSEMENT");

    JsonNode loan = created("monthly", body);
    String loanNo = loan.get("loanNumber").asText();
    assertThat(loanNo).matches("ML-" + today.getYear() + "-\\d{5}");
    assertThat(loan.get("pricingModel").asText()).isEqualTo("FIXED_TOTAL");
    assertThat(loan.get("termDays").asInt()).isEqualTo(30);
    assertThat(loan.get("inputMode").isNull()).isTrue();

    JsonNode first = collect(loanNo, "5000.00", today.minusDays(15)).get("receipt");
    assertThat(first.get("principalPortion").asText()).isEqualTo("5000.00");
    assertThat(first.get("interestPortion").asText()).isEqualTo("0.00");

    JsonNode b =
        body(call(get("/api/v1/loans/" + loanNo).with(bearer(admin)))).at("/data/balances");
    assertThat(b.get("daysPastDue").asInt()).isEqualTo(5);
    assertThat(b.get("arrears").asText()).isEqualTo("7000.00");
    assertThat(b.get("delinquencyState").asText()).isEqualTo("PAST_MATURITY");
    JsonNode rows =
        body(call(get("/api/v1/loans/" + loanNo + "/calendar").with(bearer(admin))))
            .at("/data/rows");
    JsonNode installment = null;
    for (JsonNode row : rows) {
      assertThat(row.get("kind").asText()).isNotEqualTo("EXTENSION");
      if (row.get("kind").asText().equals("INSTALLMENT")) {
        installment = row;
      }
    }
    assertThat(installment).isNotNull();
    // 5 days late is within the 7 grace days of a monthly loan.
    assertThat(installment.get("status").asText()).isEqualTo("PARTIAL");

    JsonNode last = collect(loanNo, "7000.00", null);
    assertThat(last.at("/receipt/principalPortion").asText()).isEqualTo("5000.00");
    assertThat(last.at("/receipt/interestPortion").asText()).isEqualTo("2000.00");
    assertThat(last.get("fullyPaid").asBoolean()).isTrue();
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }

  @Test
  void monthlyPricingModelsAndRepaymentStructures() throws Exception {
    // TV-23: 3% a month for 3 months, flat; installments default to the number of months.
    Map<String, Object> rate = monthly("MONTHLY_RATE");
    rate.put("repaymentType", "INSTALLMENTS");
    rate.put("ratePercent", "3");
    rate.put("months", 3);
    rate.put("firstDueDate", today.plusDays(10).toString());
    JsonNode p = previewed("monthly", rate);
    assertThat(p.get("totalPayable").asText()).isEqualTo("10900.00");
    assertThat(p.get("months").asInt()).isEqualTo(3);
    assertThat(p.get("schedule"))
        .extracting(l -> l.get("amount").asText())
        .containsExactly("3633.33", "3633.33", "3633.34");
    assertThat(p.get("warnings"))
        .extracting(w -> w.get("code").asText())
        .containsExactly("INSTALLMENT_HAS_PAISE");
    rate.put("acknowledgedWarnings", List.of("INSTALLMENT_HAS_PAISE"));
    JsonNode loan = created("monthly", rate);
    assertThat(loan.get("pricingModel").asText()).isEqualTo("MONTHLY_RATE");
    assertThat(new BigDecimal(loan.get("ratePercent").asText())).isEqualByComparingTo("3");
    assertThat(loan.get("installmentCount").asInt()).isEqualTo(3);
    assertThat(loan.get("termDays").isNull()).isTrue();
    String audit =
        jdbc.queryForObject(
            "SELECT after_data::text FROM audit_logs WHERE entity_type = 'LOAN' AND entity_id = ?",
            String.class,
            loan.get("loanNumber").asText());
    assertThat(audit).containsPattern("\"months\":\\s*3");

    Map<String, Object> interest = monthly("FIXED_INTEREST");
    interest.put("interestAmount", "1500.00");
    interest.put("termDays", 45);
    interest.put("acknowledgedWarnings", List.of("CUSTOMER_HAS_ACTIVE_LOAN"));
    p = previewed("monthly", interest);
    assertThat(p.get("totalPayable").asText()).isEqualTo("11500.00");
    assertThat(p.get("expectedEndDate").asText()).isEqualTo(today.plusDays(45).toString());

    Map<String, Object> custom = monthly("CUSTOM");
    custom.put(
        "installments",
        List.of(
            Map.of("dueDate", today.plusDays(30).toString(), "amount", "6000.00"),
            Map.of("dueDate", today.plusDays(75).toString(), "amount", "6500.00")));
    p = previewed("monthly", custom);
    assertThat(p.get("repaymentType").asText()).isEqualTo("INSTALLMENTS");
    assertThat(p.get("totalPayable").asText()).isEqualTo("12500.00");
    assertThat(p.get("firstDueDate").asText()).isEqualTo(today.plusDays(30).toString());
    assertThat(p.get("lastInstallmentAmount").asText()).isEqualTo("6500.00");
    assertThat(p.get("dueDateShifts")).isEmpty();
  }

  @Test
  void monthlyTermsAreValidatedAndProductsApply() throws Exception {
    Map<String, Object> noModel = monthly("FIXED_TOTAL");
    noModel.remove("pricingModel");
    expectFieldError(preview("monthly", noModel), "pricingModel");
    expectFieldError(preview("monthly", monthly("FLAT_TOTAL")), "pricingModel");

    Map<String, Object> customBullet = monthly("CUSTOM");
    customBullet.put("repaymentType", "BULLET");
    customBullet.put(
        "installments",
        List.of(Map.of("dueDate", today.plusDays(30).toString(), "amount", "12000")));
    expectFieldError(preview("monthly", customBullet), "repaymentType");

    Map<String, Object> unused = monthly("FIXED_TOTAL");
    unused.put("totalPayable", "12000.00");
    unused.put("ratePercent", "3");
    expectFieldError(preview("monthly", unused), "ratePercent");

    Map<String, Object> noMonths = monthly("MONTHLY_RATE");
    noMonths.put("ratePercent", "3");
    expectFieldError(preview("monthly", noMonths), "months");

    Map<String, Object> noFirstDue = monthly("FIXED_TOTAL");
    noFirstDue.put("totalPayable", "12000.00");
    noFirstDue.put("repaymentType", "INSTALLMENTS");
    noFirstDue.put("installmentCount", 2);
    expectFieldError(preview("monthly", noFirstDue), "firstDueDate");

    Map<String, Object> notIncreasing = monthly("CUSTOM");
    notIncreasing.put(
        "installments",
        List.of(
            Map.of("dueDate", today.plusDays(30).toString(), "amount", "6000.00"),
            Map.of("dueDate", today.plusDays(30).toString(), "amount", "6000.00")));
    expectFieldError(preview("monthly", notIncreasing), "installments[1].dueDate");

    Map<String, Object> below = monthly("CUSTOM");
    below.put(
        "installments",
        List.of(Map.of("dueDate", today.plusDays(30).toString(), "amount", "9000")));
    expectFieldError(preview("monthly", below), "installments");

    Map<String, Object> product = new LinkedHashMap<>();
    product.put("code", "IT-M-" + unique(6));
    product.put("name", "Monthly 20%");
    product.put("loanType", "MONTHLY");
    product.put("pricingModel", "FIXED_TOTAL");
    product.put("repaymentType", "BULLET");
    product.put("defaultTermDays", 20);
    product.put("maxInterestPercent", "25");
    String code =
        body(call(postJson("/api/v1/loan-products", toJson(product)).bearer(admin)))
            .at("/data/code")
            .asText();
    Map<String, Object> fromProduct = monthly("FIXED_TOTAL");
    fromProduct.remove("pricingModel");
    fromProduct.put("productCode", code);
    fromProduct.put("totalPayable", "12000.00");
    JsonNode p = previewed("monthly", fromProduct);
    assertThat(p.get("termDays").asInt()).isEqualTo(20);
    assertThat(p.get("expectedEndDate").asText()).isEqualTo(today.plusDays(20).toString());
    assertThat(p.at("/product/code").asText()).isEqualTo(code);

    fromProduct.put("totalPayable", "13000.00");
    expectFieldError(preview("monthly", fromProduct), "totalPayable");
    fromProduct.put("totalPayable", "12000.00");
    fromProduct.put("pricingModel", "FIXED_INTEREST");
    expectFieldError(preview("monthly", fromProduct), "pricingModel");
  }

  // ------------------------------------------------------------------ access

  @Test
  void employeesHaveNoAccessToWeeklyOrMonthlyLoans() throws Exception {
    Employee collector = createEmployee();
    assign(collector, customer);
    String mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);
    String weeklyNo = created("weekly", weekly(today.plusDays(7))).get("loanNumber").asText();
    Map<String, Object> m = monthly("FIXED_TOTAL");
    m.put("totalPayable", "12000.00");
    m.put("acknowledgedWarnings", List.of("CUSTOMER_HAS_ACTIVE_LOAN"));
    String monthlyNo = created("monthly", m).get("loanNumber").asText();

    call(postJson("/api/v1/loans/weekly/preview", toJson(weekly(today.plusDays(7)))).bearer(mine))
        .andExpect(status().isForbidden());
    call(postJson("/api/v1/loans/monthly/preview", toJson(m)).bearer(mine))
        .andExpect(status().isForbidden());
    for (String loanNo : List.of(weeklyNo, monthlyNo)) {
      call(get("/api/v1/loans/" + loanNo).with(bearer(mine))).andExpect(status().isNotFound());
      call(get("/api/v1/loans/" + loanNo + "/calendar").with(bearer(mine)))
          .andExpect(status().isNotFound());
      Map<String, Object> pay = new LinkedHashMap<>();
      pay.put("loanNumber", loanNo);
      pay.put("amount", "100.00");
      pay.put("method", "CASH");
      call(post("/api/v1/collections")
              .with(bearer(mine))
              .header("Idempotency-Key", UUID.randomUUID().toString())
              .contentType(MediaType.APPLICATION_JSON)
              .content(toJson(pay)))
          .andExpect(status().isNotFound());
    }
    call(get("/api/v1/me/loans").with(bearer(mine)))
        .andExpect(jsonPath("$.data.length()").value(0));
    call(get("/api/v1/me/collections/today").with(bearer(mine)))
        .andExpect(jsonPath("$.data.items.length()").value(0));
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE action = 'ACCESS_DENIED_SCOPE'"
                    + " AND entity_id IN (?, ?)",
                Long.class,
                weeklyNo,
                monthlyNo))
        .isPositive();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM payments", Long.class)).isZero();
    assertThat(
            jdbc.queryForObject(
                "SELECT sum(original_principal) FROM loan_accounts", BigDecimal.class))
        .isEqualByComparingTo("20000.00");
  }
}
