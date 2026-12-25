package com.theroyal.topup;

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

/**
 * Top-ups (spec §8, Q-9/Q-28): a collector or admin asks, an admin decides; approval disburses,
 * supersedes the future installments and appends one combined schedule segment, arrears untouched.
 */
class TopupIT extends IntegrationTest {

  @Autowired AuditLogRepository auditLogs;
  @Autowired Clock clock;

  String admin;
  String mine;
  LocalDate today;
  Employee collector;
  Customer customer;

  @BeforeEach
  void setUp() throws Exception {
    admin = adminToken();
    today = LocalDate.now(clock);
    collector = createEmployee();
    customer = createCustomer("Kamla Devi");
    assign(collector, customer);
    mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);
  }

  // ------------------------------------------------------------------ helpers

  /** ₹20,000 → ₹24,000 over 120 days (₹200/day), disbursed {@code daysBack} days ago. */
  String dailyLoan(int daysBack) throws Exception {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("customerId", customer.getPublicId().toString());
    body.put("principal", "20000.00");
    body.put("inputMode", "TOTAL");
    body.put("totalPayable", "24000.00");
    body.put("installmentCount", 120);
    body.put("disbursementMethod", "CASH");
    if (daysBack > 0) {
      body.put("disbursementDate", today.minusDays(daysBack).toString());
      body.put("acknowledgedWarnings", List.of("BACKDATED_DISBURSEMENT"));
    }
    return created("daily", body);
  }

  String created(String type, Map<String, Object> body) throws Exception {
    return body(call(post("/api/v1/loans/" + type)
                .with(bearer(admin))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(toJson(body)))
            .andExpect(status().isCreated()))
        .at("/data/loanNumber")
        .asText();
  }

  String pay(String token, String loanNo, String amount) throws Exception {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("loanNumber", loanNo);
    body.put("amount", amount);
    body.put("method", "CASH");
    return body(call(post("/api/v1/collections")
                .with(bearer(token))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(toJson(body)))
            .andExpect(status().isCreated()))
        .at("/data/receipt/receiptNumber")
        .asText();
  }

  ResultActions request(String token, String loanNo, String amount) throws Exception {
    return call(
        postJson(
                "/api/v1/loans/" + loanNo + "/topups",
                toJson(Map.of("amount", amount, "reason", "Stock for the festival season")))
            .bearer(token));
  }

  String requested(String token, String loanNo, String amount) throws Exception {
    return body(request(token, loanNo, amount).andExpect(status().isCreated()))
        .at("/data/id")
        .asText();
  }

  ResultActions preview(String id, Map<String, Object> terms) throws Exception {
    return call(postJson("/api/v1/topups/" + id + "/preview", toJson(terms)).bearer(admin));
  }

  ResultActions approve(String id, Map<String, Object> terms, UUID key) throws Exception {
    return call(
        post("/api/v1/topups/" + id + "/approve")
            .with(bearer(admin))
            .header("Idempotency-Key", key.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(terms)));
  }

  /** The lines of a top-up's journal, as "code:debit:credit". */
  List<String> journal(String topupId) {
    return jdbc.queryForList(
        "SELECT a.code || ':' || e.debit || ':' || e.credit FROM ledger_entries e"
            + " JOIN ledger_accounts a ON a.id = e.account_id"
            + " JOIN ledger_journals j ON j.id = e.journal_id"
            + " JOIN loan_topups t ON t.id = j.topup_id"
            + " WHERE t.public_id = ?::uuid AND j.txn_type = 'TOPUP_DISBURSEMENT' ORDER BY e.id",
        String.class,
        topupId);
  }

  BigDecimal receivable(String loanNo) {
    return jdbc.queryForObject(
        "SELECT coalesce(sum(e.debit - e.credit), 0) FROM ledger_entries e"
            + " JOIN ledger_accounts a ON a.id = e.account_id"
            + " JOIN loan_accounts l ON l.id = e.loan_id"
            + " WHERE l.loan_number = ? AND a.code = '1200'",
        BigDecimal.class,
        loanNo);
  }

  // ------------------------------------------------------------------ tests

  @Test
  void collectorAsksAndAnAdminDisbursesACombinedSegment() throws Exception {
    String loanNo = dailyLoan(0);
    String advance = pay(mine, loanNo, "200.00"); // paid ahead on installment 1 (due tomorrow)

    String id = requested(mine, loanNo, "5000.00");
    request(mine, loanNo, "1000.00")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("TOPUP_ALREADY_REQUESTED"));
    Employee other = createEmployee();
    String stranger = tokenFor(users.findById(other.getUser().getId()).orElseThrow(), PASSWORD);
    request(stranger, loanNo, "1000.00").andExpect(status().isNotFound());
    call(get("/api/v1/topups/" + id).with(bearer(mine))).andExpect(status().isForbidden());
    call(get("/api/v1/me/requests").with(bearer(mine)))
        .andExpect(jsonPath("$.data.topups.length()").value(1))
        .andExpect(jsonPath("$.data.topups[0].status").value("REQUESTED"))
        .andExpect(jsonPath("$.data.topups[0].requestedAmount").value("5000.00"));
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) > 0 FROM notifications WHERE title = ?",
                Boolean.class,
                "Top-up requested: " + loanNo))
        .isTrue();
    call(get("/api/v1/topups?status=REQUESTED&loan=" + loanNo).with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].id").value(id));

    // Defaults: the requested amount, the loan's own 20 % interest, the current ₹200, today.
    JsonNode p = body(preview(id, Map.of()).andExpect(status().isOk())).get("data");
    assertThat(p.get("amount").asText()).isEqualTo("5000.00");
    assertThat(p.get("interestAmount").asText()).isEqualTo("1000.00");
    assertThat(p.get("interestBasis").asText()).isEqualTo("LOAN_RATE");
    assertThat(p.get("installmentAmount").asText()).isEqualTo("200.00");
    assertThat(p.get("effectiveDate").asText()).isEqualTo(today.toString());
    assertThat(p.get("futureUnpaid").asText()).isEqualTo("23800.00");
    assertThat(p.get("supersededInstallments").asInt()).isEqualTo(120);
    assertThat(p.get("segmentTotal").asText()).isEqualTo("29800.00");
    assertThat(p.get("segmentInstallments").asInt()).isEqualTo(149);
    assertThat(p.get("segmentFirstDueDate").asText()).isEqualTo(today.plusDays(1).toString());
    assertThat(p.get("newExpectedEndDate").asText()).isEqualTo(today.plusDays(149).toString());
    assertThat(p.at("/after/principal").asText()).isEqualTo("25000.00");
    assertThat(p.at("/after/totalPayable").asText()).isEqualTo("30000.00");
    assertThat(p.at("/after/totalOutstanding").asText()).isEqualTo("29800.00");
    assertThat(p.at("/after/principalOutstanding").asText()).isEqualTo("24800.00");
    assertThat(p.get("warnings")).isEmpty();

    approve(id, Map.of(), UUID.randomUUID())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("disbursementMethod"));
    UUID key = UUID.randomUUID();
    JsonNode done =
        body(approve(id, Map.of("disbursementMethod", "CASH"), key).andExpect(status().isOk()))
            .get("data");
    assertThat(done.at("/topup/status").asText()).isEqualTo("DISBURSED");
    assertThat(done.at("/topup/amount").asText()).isEqualTo("5000.00");
    assertThat(done.at("/loan/principal").asText()).isEqualTo("20000.00");
    assertThat(done.at("/loan/topupPrincipal").asText()).isEqualTo("5000.00");
    assertThat(done.at("/loan/interest").asText()).isEqualTo("5000.00");
    assertThat(done.at("/loan/totalPayable").asText()).isEqualTo("30000.00");
    assertThat(done.at("/loan/installmentCount").asInt()).isEqualTo(149);
    assertThat(done.at("/loan/expectedEndDate").asText()).isEqualTo(today.plusDays(149).toString());
    assertThat(done.at("/loan/balances/totalOutstanding").asText()).isEqualTo("29800.00");
    assertThat(done.at("/loan/principalOutstanding").asText()).isEqualTo("24800.00");
    assertThat(journal(id)).containsExactly("1200:5000.00:0.00", "1000:0.00:5000.00");
    assertThat(receivable(loanNo)).isEqualByComparingTo("24800.00");

    approve(id, Map.of("disbursementMethod", "CASH"), key)
        .andExpect(status().isOk())
        .andExpect(header().string("Idempotent-Replayed", "true"));
    approve(id, Map.of("disbursementMethod", "CASH"), UUID.randomUUID())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("TOPUP_ALREADY_DECIDED"));
    assertThat(journal(id)).hasSize(2);

    // The old rows stay (hidden by default) with their allocations; the segment is version 2.
    JsonNode rows =
        body(call(get("/api/v1/loans/" + loanNo + "/installments").with(bearer(admin))))
            .get("data");
    assertThat(rows).hasSize(149);
    assertThat(rows.get(0).get("seq").asInt()).isEqualTo(1);
    assertThat(rows.get(0).get("allocated").asText()).isEqualTo("0.00");
    assertThat(rows.get(148).get("expected").asText()).isEqualTo("200.00");
    assertThat(
            body(call(
                    get("/api/v1/loans/" + loanNo + "/installments?includeSuperseded=true")
                        .with(bearer(admin))))
                .get("data"))
        .hasSize(269);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM loan_installments i JOIN loan_accounts l ON l.id = i.loan_id"
                    + " WHERE l.loan_number = ? AND i.status = 'SUPERSEDED'"
                    + " AND i.allocated_amount = 200",
                Long.class,
                loanNo))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT v.version_no || ':' || v.reason FROM loan_schedule_versions v"
                    + " JOIN loan_topups t ON t.id = v.topup_id WHERE t.public_id = ?::uuid",
                String.class,
                id))
        .isEqualTo("2:TOPUP");

    // A receipt that paid a superseded installment can no longer be reversed.
    call(post("/api/v1/collections/" + advance + "/reverse")
            .with(bearer(admin))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(Map.of("reason", "Entered on the wrong loan"))))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("PAYMENT_BEFORE_SCHEDULE_CHANGE"));
    // New collections go to the new segment.
    pay(mine, loanNo, "200.00");
    call(get("/api/v1/loans/" + loanNo + "/installments").with(bearer(admin)))
        .andExpect(jsonPath("$.data[0].allocated").value("200.00"));
    call(get("/api/v1/loans/" + loanNo).with(bearer(admin)))
        .andExpect(jsonPath("$.data.balances.totalOutstanding").value("29600.00"))
        .andExpect(jsonPath("$.data.principalOutstanding").value("24600.00"));
    assertThat(receivable(loanNo)).isEqualByComparingTo("24600.00");

    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM notifications WHERE user_id = ? AND title = ?",
                Long.class,
                collector.getUser().getId(),
                "Top-up approved: " + loanNo))
        .isEqualTo(1);
    assertThat(
            auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("LOAN", loanNo).stream()
                .map(AuditLog::getAction))
        .contains("TOPUP_REQUESTED", "TOPUP_DISBURSED");
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }

  @Test
  void arrearsStayOwedAndWarningsMustBeAcknowledged() throws Exception {
    String loanNo = dailyLoan(10); // installments due from 9 days ago; nothing paid
    String id = requested(admin, loanNo, "2000.00");

    Map<String, Object> terms = new LinkedHashMap<>();
    terms.put("interestAmount", "0.00");
    terms.put("installmentAmount", "250.00");
    terms.put("effectiveDate", today.minusDays(1).toString());
    preview(id, terms)
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("effectiveDate"));
    terms.remove("effectiveDate");
    JsonNode p = body(preview(id, terms).andExpect(status().isOk())).get("data");
    assertThat(p.get("supersededInstallments").asInt()).isEqualTo(110);
    assertThat(p.get("futureUnpaid").asText()).isEqualTo("22000.00");
    assertThat(p.get("arrears").asText()).isEqualTo("1800.00");
    assertThat(p.get("segmentTotal").asText()).isEqualTo("24000.00");
    assertThat(p.get("segmentInstallments").asInt()).isEqualTo(96);
    assertThat(p.get("warnings"))
        .extracting(w -> w.get("code").asText())
        .containsExactlyInAnyOrder("ZERO_INTEREST", "LOAN_HAS_ARREARS");

    terms.put("disbursementMethod", "UPI");
    approve(id, terms, UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("WARNINGS_NOT_ACKNOWLEDGED"));
    terms.put("acknowledgedWarnings", List.of("ZERO_INTEREST", "LOAN_HAS_ARREARS"));
    JsonNode done = body(approve(id, terms, UUID.randomUUID()).andExpect(status().isOk()));
    assertThat(done.at("/data/loan/installmentCount").asInt()).isEqualTo(106);
    assertThat(done.at("/data/loan/installmentAmount").asText()).isEqualTo("250.00");
    assertThat(done.at("/data/loan/interest").asText()).isEqualTo("4000.00");
    assertThat(done.at("/data/loan/balances/arrears").asText()).isEqualTo("1800.00");
    assertThat(journal(id)).containsExactly("1200:2000.00:0.00", "1100:0.00:2000.00");

    JsonNode rows =
        body(call(get("/api/v1/loans/" + loanNo + "/installments").with(bearer(admin))))
            .get("data");
    assertThat(rows).hasSize(106);
    assertThat(rows.get(9).get("dueDate").asText()).isEqualTo(today.toString());
    assertThat(rows.get(10).get("seq").asInt()).isEqualTo(11);
    assertThat(rows.get(10).get("dueDate").asText()).isEqualTo(today.plusDays(1).toString());
    assertThat(rows.get(10).get("expected").asText()).isEqualTo("250.00");

    // The arrears are collected first, before the new segment.
    pay(admin, loanNo, "1800.00");
    call(get("/api/v1/loans/" + loanNo).with(bearer(admin)))
        .andExpect(jsonPath("$.data.balances.arrears").value("0.00"));
    call(get("/api/v1/loans/" + loanNo + "/installments").with(bearer(admin)))
        .andExpect(jsonPath("$.data[8].allocated").value("200.00"))
        .andExpect(jsonPath("$.data[10].allocated").value("0.00"));
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }

  @Test
  void rejectionsTypesAndScope() throws Exception {
    // Weekly loans can be topped up by the admin; collectors never see them.
    Map<String, Object> weekly = new LinkedHashMap<>();
    weekly.put("customerId", customer.getPublicId().toString());
    weekly.put("principal", "10000.00");
    weekly.put("inputMode", "TOTAL");
    weekly.put("totalPayable", "12000.00");
    weekly.put("installmentCount", 12);
    weekly.put("firstDueDate", today.plusDays(7).toString());
    weekly.put("disbursementMethod", "CASH");
    String weeklyNo = created("weekly", weekly);
    request(mine, weeklyNo, "1000.00").andExpect(status().isNotFound());
    String id = requested(admin, weeklyNo, "3000.00");

    call(postJson("/api/v1/topups/" + id + "/reject", "{}").bearer(admin))
        .andExpect(status().isBadRequest());
    call(postJson("/api/v1/topups/" + id + "/reject", toJson(Map.of("note", "Repay first")))
            .bearer(admin))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("REJECTED"))
        .andExpect(jsonPath("$.data.decisionNote").value("Repay first"));
    approve(id, Map.of("disbursementMethod", "CASH"), UUID.randomUUID())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("TOPUP_ALREADY_DECIDED"));
    // A decided request no longer blocks a new one, and can never change again.
    requested(admin, weeklyNo, "2000.00");
    assertRefused(
        "can no longer change",
        "UPDATE loan_topups SET requested_amount = 1 WHERE public_id = ?::uuid",
        id);
    assertRefused("append-only", "DELETE FROM loan_topups WHERE public_id = ?::uuid", id);

    // Monthly loans are renewed, not topped up.
    Map<String, Object> monthly = new LinkedHashMap<>();
    monthly.put("customerId", customer.getPublicId().toString());
    monthly.put("principal", "10000.00");
    monthly.put("pricingModel", "FIXED_TOTAL");
    monthly.put("totalPayable", "12000.00");
    monthly.put("disbursementMethod", "CASH");
    monthly.put("acknowledgedWarnings", List.of("CUSTOMER_HAS_ACTIVE_LOAN"));
    String monthlyNo = created("monthly", monthly);
    request(admin, monthlyNo, "1000.00")
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("TOPUP_NOT_SUPPORTED"));
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }
}
