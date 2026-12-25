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

/** A-09/A-10: daily loan preview, creation + disbursement, reads and scope. */
class DailyLoanIT extends IntegrationTest {

  @Autowired AuditLogRepository auditLogs;
  @Autowired Clock clock;

  String admin;
  LocalDate today;
  Employee collector;
  Customer customer;

  @BeforeEach
  void setUp() throws Exception {
    admin = adminToken();
    today = LocalDate.now(clock);
    collector = createEmployee();
    customer = createCustomer("Ramesh Gupta");
    assign(collector, customer);
  }

  Map<String, Object> l1() {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("customerId", customer.getPublicId().toString());
    body.put("principal", "20000.00");
    body.put("inputMode", "TOTAL");
    body.put("totalPayable", "24000.00");
    body.put("installmentCount", 120);
    body.put("disbursementMethod", "CASH");
    return body;
  }

  ResultActions preview(Map<String, Object> body) throws Exception {
    return call(postJson("/api/v1/loans/daily/preview", toJson(body)).bearer(admin));
  }

  ResultActions create(Map<String, Object> body, UUID key) throws Exception {
    return call(
        post("/api/v1/loans/daily")
            .with(bearer(admin))
            .header("Idempotency-Key", key.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body)));
  }

  JsonNode created(Map<String, Object> body) throws Exception {
    return body(create(body, UUID.randomUUID()).andExpect(status().isCreated())).get("data");
  }

  @Test
  void previewComputesTermsScheduleAndHolidaysWithoutSaving() throws Exception {
    LocalDate holiday = today.plusDays(10);
    em.persist(new Holiday(holiday, "Test festival", null));
    JsonNode p = body(preview(l1()).andExpect(status().isOk())).get("data");

    assertThat(p.get("interest").asText()).isEqualTo("4000.00");
    assertThat(p.get("installmentAmount").asText()).isEqualTo("200.00");
    assertThat(p.get("lastInstallmentAmount").asText()).isEqualTo("200.00");
    assertThat(p.get("interestPercent").asText()).isEqualTo("20.0000");
    assertThat(p.get("disbursementDate").asText()).isEqualTo(today.toString());
    assertThat(p.get("firstDueDate").asText()).isEqualTo(today.plusDays(1).toString());
    // 120 collection days from tomorrow, one holiday skipped.
    assertThat(p.get("expectedEndDate").asText()).isEqualTo(today.plusDays(121).toString());
    assertThat(p.get("holidaysSkipped").get(0).asText()).isEqualTo(holiday.toString());
    assertThat(p.get("collectionDays")).hasSize(7);
    assertThat(p.get("graceDays").asInt()).isEqualTo(3);
    assertThat(p.get("schedulePreview")).hasSize(13);
    assertThat(p.get("collector").get("employeeCode").asText())
        .isEqualTo(collector.getEmployeeCode());
    assertThat(p.get("warnings")).isEmpty();
    assertThat(jdbc.queryForObject("SELECT count(*) FROM loan_accounts", Long.class)).isZero();
  }

  @Test
  void createDisbursesOnceWithJournalScheduleAndAudit() throws Exception {
    UUID key = UUID.randomUUID();
    JsonNode loan =
        body(create(l1(), key)
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "false")))
            .get("data");
    String loanNo = loan.get("loanNumber").asText();
    assertThat(loanNo).matches("DL-" + today.getYear() + "-\\d{5}");
    assertThat(loan.get("status").asText()).isEqualTo("ACTIVE");
    assertThat(loan.get("principal").asText()).isEqualTo("20000.00");
    assertThat(loan.get("totalPayable").asText()).isEqualTo("24000.00");
    assertThat(loan.get("collector").get("employeeCode").asText())
        .isEqualTo(collector.getEmployeeCode());
    JsonNode b = loan.get("balances");
    assertThat(b.get("totalOutstanding").asText()).isEqualTo("24000.00");
    assertThat(b.get("arrears").asText()).isEqualTo("0.00");
    assertThat(b.get("delinquencyState").asText()).isEqualTo("CURRENT");
    assertThat(b.get("projectedCompletionDate").asText())
        .isEqualTo(loan.get("expectedEndDate").asText());
    assertThat(loan.get("principalOutstanding").asText()).isEqualTo("20000.00");
    assertThat(loan.get("interestRecognized").asText()).isEqualTo("0.00");

    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM loan_installments i JOIN loan_accounts l ON l.id = i.loan_id"
                    + " WHERE l.loan_number = ?",
                Long.class,
                loanNo))
        .isEqualTo(120);
    List<Map<String, Object>> lines =
        jdbc.queryForList(
            "SELECT a.code, e.debit, e.credit FROM ledger_entries e"
                + " JOIN ledger_accounts a ON a.id = e.account_id"
                + " JOIN ledger_journals j ON j.id = e.journal_id"
                + " JOIN loan_accounts l ON l.id = j.loan_id"
                + " WHERE l.loan_number = ? AND j.txn_type = 'DISBURSEMENT' ORDER BY e.id",
            loanNo);
    assertThat(lines).hasSize(2);
    assertThat(lines.get(0)).containsEntry("code", "1200");
    assertThat((BigDecimal) lines.get(0).get("debit")).isEqualByComparingTo("20000.00");
    assertThat(lines.get(1)).containsEntry("code", "1000");
    assertThat((BigDecimal) lines.get(1).get("credit")).isEqualByComparingTo("20000.00");
    // The deferred balance check passes for everything written so far.
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");

    assertThat(
            auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("LOAN", loanNo).stream()
                .map(AuditLog::getAction))
        .containsExactly("LOAN_CREATED");

    // A retry with the same key and body replays the first response and lends nothing more.
    create(l1(), key)
        .andExpect(status().isCreated())
        .andExpect(header().string("Idempotent-Replayed", "true"))
        .andExpect(jsonPath("$.data.loanNumber").value(loanNo));
    // Same key, different request.
    Map<String, Object> other = l1();
    other.put("principal", "10000.00");
    other.put("totalPayable", "12000.00");
    create(other, key)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_KEY_REUSED"));
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM loan_accounts WHERE customer_id = ?",
                Long.class,
                customer.getId()))
        .isEqualTo(1);
  }

  @Test
  void idempotencyKeyIsRequired() throws Exception {
    call(post("/api/v1/loans/daily")
            .with(bearer(admin))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(l1())))
        .andExpect(status().isBadRequest());
  }

  @Test
  void warningsMustBeAcknowledgedAndCollectorFollowsTheLoan() throws Exception {
    created(l1());
    Employee other = createEmployee();
    Map<String, Object> second = l1();
    second.put("collectorEmployeeId", other.getPublicId().toString());
    JsonNode warnings = body(preview(second)).get("data").get("warnings");
    assertThat(warnings)
        .extracting(w -> w.get("code").asText())
        .containsExactly("CUSTOMER_HAS_ACTIVE_LOAN", "COLLECTOR_CHANGES");

    create(second, UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("WARNINGS_NOT_ACKNOWLEDGED"));

    second.put("acknowledgedWarnings", List.of("CUSTOMER_HAS_ACTIVE_LOAN", "COLLECTOR_CHANGES"));
    JsonNode loan = created(second);
    assertThat(loan.get("collector").get("employeeCode").asText())
        .isEqualTo(other.getEmployeeCode());
    call(get("/api/v1/customers/" + customer.getPublicId()).with(bearer(admin)))
        .andExpect(jsonPath("$.data.collector.employeeCode").value(other.getEmployeeCode()));
  }

  @Test
  void backdatedLoanIsImmediatelyInArrears() throws Exception {
    Map<String, Object> body = l1();
    body.put("disbursementDate", today.minusDays(10).toString());
    body.put("acknowledgedWarnings", List.of("BACKDATED_DISBURSEMENT"));
    JsonNode loan = created(body);
    JsonNode b = loan.get("balances");
    // Installments from today-9 to yesterday are unpaid: 9 × 200.
    assertThat(b.get("arrears").asText()).isEqualTo("1800.00");
    assertThat(b.get("dueToday").asText()).isEqualTo("2000.00");
    assertThat(b.get("daysPastDue").asInt()).isEqualTo(9);
    assertThat(b.get("missedInstallments").asInt()).isEqualTo(9);
    assertThat(b.get("delinquencyState").asText()).isEqualTo("IN_ARREARS");
    assertThat(b.get("projectedDaysVsContract").asLong()).isEqualTo(9);
    String loanNo = loan.get("loanNumber").asText();
    assertThat(
            jdbc.queryForObject(
                "SELECT delinquency_state FROM loan_accounts WHERE loan_number = ?",
                String.class,
                loanNo))
        .isEqualTo("IN_ARREARS");
    assertThat(
            jdbc.queryForObject(
                "SELECT j.txn_date FROM ledger_journals j JOIN loan_accounts l ON l.id = j.loan_id"
                    + " WHERE l.loan_number = ?",
                LocalDate.class,
                loanNo))
        .isEqualTo(today.minusDays(10));

    JsonNode rows =
        body(call(
                get("/api/v1/loans/" + loanNo + "/calendar")
                    .param("from", today.minusDays(9).toString())
                    .param("to", today.toString())
                    .with(bearer(admin))))
            .get("data")
            .get("rows");
    assertThat(rows).hasSize(10);
    assertThat(rows.get(0).get("status").asText()).isEqualTo("OVERDUE");
    assertThat(rows.get(8).get("status").asText()).isEqualTo("MISSED");
    assertThat(rows.get(9).get("status").asText()).isEqualTo("PENDING");
    assertThat(rows.get(9).get("runningOutstanding").asText()).isEqualTo("24000.00");
  }

  @Test
  void productDefaultsAndLimits() throws Exception {
    Map<String, Object> product = new LinkedHashMap<>();
    product.put("code", "IT-D-" + unique(6));
    product.put("name", "Daily 100");
    product.put("loanType", "DAILY");
    product.put("defaultInstallmentCount", 100);
    product.put("defaultRatePercent", "20");
    product.put("maxInterestPercent", "25");
    product.put(
        "collectionDays",
        List.of("MONDAY", "TUESDAY", "WEDNESDAY", "THURSDAY", "FRIDAY", "SATURDAY"));
    product.put("graceDays", 2);
    product.put("minPrincipal", "5000");
    product.put("maxPrincipal", "50000");
    String code =
        body(call(postJson("/api/v1/loan-products", toJson(product)).bearer(admin)))
            .get("data")
            .get("code")
            .asText();

    Map<String, Object> body = new LinkedHashMap<>();
    body.put("customerId", customer.getPublicId().toString());
    body.put("productCode", code.toLowerCase());
    body.put("principal", "15000");
    body.put("inputMode", "RATE");
    body.put("disbursementMethod", "UPI");
    JsonNode p = body(preview(body).andExpect(status().isOk())).get("data");
    assertThat(p.get("totalPayable").asText()).isEqualTo("18000.00");
    assertThat(p.get("installmentCount").asInt()).isEqualTo(100);
    assertThat(p.get("installmentAmount").asText()).isEqualTo("180.00");
    assertThat(p.get("collectionDays")).hasSize(6);
    assertThat(p.get("graceDays").asInt()).isEqualTo(2);
    assertThat(p.get("product").get("code").asText()).isEqualTo(code);

    JsonNode loan = created(body);
    assertThat(loan.get("ratePercent").asText()).isEqualTo("20.0000");
    assertThat(loan.get("inputMode").asText()).isEqualTo("RATE");
    assertThat(
            jdbc.queryForObject(
                "SELECT a.code FROM ledger_entries e JOIN ledger_accounts a ON a.id = e.account_id"
                    + " JOIN ledger_journals j ON j.id = e.journal_id JOIN loan_accounts l"
                    + " ON l.id = j.loan_id WHERE l.loan_number = ? AND e.credit > 0",
                String.class,
                loan.get("loanNumber").asText()))
        .isEqualTo("1100");

    body.put("principal", "60000");
    preview(body)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("principal"));
    body.put("principal", "15000");
    body.put("ratePercent", "30");
    preview(body)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("ratePercent"));
  }

  @Test
  void invalidTermsAreRejectedPerField() throws Exception {
    Map<String, Object> future = l1();
    future.put("disbursementDate", today.plusDays(1).toString());
    future.put("firstDueDate", today.toString());
    JsonNode details =
        body(preview(future).andExpect(status().isBadRequest())).get("error").get("details");
    assertThat(details)
        .extracting(d -> d.get("field").asText())
        .containsExactly("disbursementDate", "firstDueDate");

    Map<String, Object> below = l1();
    below.put("totalPayable", "19000");
    preview(below)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("totalPayable"));

    Map<String, Object> noRate = l1();
    noRate.put("inputMode", "RATE");
    preview(noRate)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("ratePercent"));

    Map<String, Object> numeric = l1();
    numeric.put("principal", 20000);
    preview(numeric).andExpect(status().isBadRequest());

    jdbc.update("UPDATE customers SET status = 'INACTIVE' WHERE id = ?", customer.getId());
    preview(l1())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("CUSTOMER_NOT_ACTIVE"));
  }

  @Test
  void collectorsSeeOnlyTheirCustomersDailyLoansWithoutTheSplit() throws Exception {
    String loanNo = created(l1()).get("loanNumber").asText();
    String mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);

    JsonNode view =
        body(call(get("/api/v1/loans/" + loanNo).with(bearer(mine))).andExpect(status().isOk()))
            .get("data");
    assertThat(view.get("customerName").asText()).isEqualTo("Ramesh Gupta");
    assertThat(view.get("installmentAmount").asText()).isEqualTo("200.00");
    assertThat(view.has("interest")).isFalse();
    assertThat(view.has("principalRecovered")).isFalse();
    assertThat(view.has("notes")).isFalse();
    call(get("/api/v1/loans/" + loanNo + "/installments").with(bearer(mine)))
        .andExpect(jsonPath("$.data.length()").value(120));
    call(get("/api/v1/me/loans").with(bearer(mine)))
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].loanNumber").value(loanNo));

    Employee stranger = createEmployee();
    String theirs = tokenFor(users.findById(stranger.getUser().getId()).orElseThrow(), PASSWORD);
    call(get("/api/v1/loans/" + loanNo).with(bearer(theirs))).andExpect(status().isNotFound());
    call(get("/api/v1/loans/" + loanNo + "/calendar").with(bearer(theirs)))
        .andExpect(status().isNotFound());
    call(get("/api/v1/me/loans").with(bearer(theirs)))
        .andExpect(jsonPath("$.data.length()").value(0));
    assertThat(
            auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("LOAN", loanNo).stream()
                .map(AuditLog::getAction))
        .contains("ACCESS_DENIED_SCOPE");

    call(get("/api/v1/loans").with(bearer(mine))).andExpect(status().isForbidden());
    call(postJson("/api/v1/loans/daily/preview", toJson(l1())).bearer(mine))
        .andExpect(status().isForbidden());
    call(get("/api/v1/ledger/accounts").with(bearer(mine))).andExpect(status().isForbidden());
  }

  @Test
  void adminListAndLedgerViews() throws Exception {
    String loanNo = created(l1()).get("loanNumber").asText();
    call(get("/api/v1/loans").param("q", "ramesh").with(bearer(admin)))
        .andExpect(jsonPath("$.data[0].loanNumber").value(loanNo))
        .andExpect(jsonPath("$.data[0].balances.totalOutstanding").value("24000.00"))
        .andExpect(jsonPath("$.data[0].collector.employeeCode").value(collector.getEmployeeCode()));
    call(get("/api/v1/loans")
            .param("employeeId", collector.getPublicId().toString())
            .param("status", "ACTIVE")
            .with(bearer(admin)))
        .andExpect(jsonPath("$.meta.totalElements").value(1));

    call(get("/api/v1/ledger/journals").param("loan", loanNo).with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].txnType").value("DISBURSEMENT"))
        .andExpect(jsonPath("$.data[0].loanNumber").value(loanNo))
        .andExpect(jsonPath("$.data[0].journalNo").value(org.hamcrest.Matchers.startsWith("JV-")))
        .andExpect(jsonPath("$.data[0].lines.length()").value(2));

    JsonNode accounts = body(call(get("/api/v1/ledger/accounts").with(bearer(admin)))).get("data");
    BigDecimal receivable = BigDecimal.ZERO;
    BigDecimal cash = BigDecimal.ZERO;
    for (JsonNode a : accounts) {
      if (a.get("code").asText().equals("1200")) {
        receivable = new BigDecimal(a.get("balance").asText());
      }
      if (a.get("code").asText().equals("1000")) {
        cash = new BigDecimal(a.get("balance").asText());
      }
    }
    // Spec §14 invariant: 1200 = Σ principal outstanding over all loans.
    BigDecimal principalOutstanding =
        jdbc.queryForObject(
            "SELECT coalesce(sum(original_principal + topup_principal_total - principal_recovered"
                + " - principal_written_off), 0) FROM loan_accounts",
            BigDecimal.class);
    assertThat(receivable).isEqualByComparingTo(principalOutstanding);
    // Cash is a debit-normal account: the API balance equals Σ debit − Σ credit of its entries.
    assertThat(cash)
        .isEqualByComparingTo(
            jdbc.queryForObject(
                "SELECT coalesce(sum(e.debit - e.credit), 0) FROM ledger_entries e"
                    + " JOIN ledger_accounts a ON a.id = e.account_id WHERE a.code = '1000'",
                BigDecimal.class));
  }
}
