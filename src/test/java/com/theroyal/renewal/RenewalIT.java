package com.theroyal.renewal;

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
 * Renewals (spec §10, Q-8): settle-and-new and carry-forward (TV-17, TV-18), the non-cash
 * settlement of the old loan, the combined journal and the rules that guard both loans.
 */
class RenewalIT extends IntegrationTest {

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
    customer = createCustomer("Ramesh Gupta");
    assign(collector, customer);
    mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);
  }

  // ------------------------------------------------------------------ helpers

  Map<String, Object> daily(String principal, String total) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("customerId", customer.getPublicId().toString());
    body.put("principal", principal);
    body.put("inputMode", "TOTAL");
    body.put("totalPayable", total);
    body.put("installmentCount", 120);
    body.put("disbursementMethod", "CASH");
    return body;
  }

  Map<String, Object> weekly(String principal, String total) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("customerId", customer.getPublicId().toString());
    body.put("principal", principal);
    body.put("inputMode", "TOTAL");
    body.put("totalPayable", total);
    body.put("installmentCount", 12);
    body.put("firstDueDate", today.plusDays(7).toString());
    body.put("disbursementMethod", "CASH");
    return body;
  }

  String create(String type, Map<String, Object> body) throws Exception {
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
    return body(collect(token, loanNo, amount, "CASH").andExpect(status().isCreated()))
        .at("/data/receipt/receiptNumber")
        .asText();
  }

  ResultActions collect(String token, String loanNo, String amount, String method)
      throws Exception {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("loanNumber", loanNo);
    body.put("amount", amount);
    body.put("method", method);
    return call(
        post("/api/v1/collections")
            .with(bearer(token))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body)));
  }

  Map<String, Object> renewal(String mode, String type, Map<String, Object> terms) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("mode", mode);
    body.put("reason", "Good repayment record, wants a bigger loan");
    body.put(type, terms);
    return body;
  }

  ResultActions preview(String token, String loanNo, Map<String, Object> body) throws Exception {
    return call(
        postJson("/api/v1/loans/" + loanNo + "/renewal/preview", toJson(body)).bearer(token));
  }

  ResultActions renew(String token, String loanNo, Map<String, Object> body, UUID key)
      throws Exception {
    return call(
        post("/api/v1/loans/" + loanNo + "/renewal")
            .with(bearer(token))
            .header("Idempotency-Key", key.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body)));
  }

  JsonNode renewed(String loanNo, Map<String, Object> body) throws Exception {
    return body(renew(admin, loanNo, body, UUID.randomUUID()).andExpect(status().isCreated()))
        .get("data");
  }

  /** The renewal journal of an old loan, as "code:loanNo:debit:credit" ("-" for no loan). */
  List<String> journal(String oldLoanNo) {
    return jdbc.queryForList(
        "SELECT a.code || ':' || coalesce(l.loan_number, '-') || ':' || e.debit || ':' || e.credit"
            + " FROM ledger_entries e JOIN ledger_accounts a ON a.id = e.account_id"
            + " JOIN ledger_journals j ON j.id = e.journal_id"
            + " JOIN loan_renewals r ON r.id = j.renewal_id"
            + " LEFT JOIN loan_accounts l ON l.id = e.loan_id"
            + " WHERE j.txn_type = 'RENEWAL_SETTLEMENT'"
            + " AND r.old_loan_id = (SELECT id FROM loan_accounts WHERE loan_number = ?)"
            + " ORDER BY e.id",
        String.class,
        oldLoanNo);
  }

  BigDecimal balance(String loanNo, String code) {
    return jdbc.queryForObject(
        "SELECT coalesce(sum(e.debit - e.credit), 0) FROM ledger_entries e"
            + " JOIN ledger_accounts a ON a.id = e.account_id"
            + " JOIN loan_accounts l ON l.id = e.loan_id"
            + " WHERE l.loan_number = ? AND a.code = ?",
        BigDecimal.class,
        loanNo,
        code);
  }

  long journals(String loanNo, String type) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM ledger_journals j JOIN loan_accounts l ON l.id = j.loan_id"
            + " WHERE l.loan_number = ? AND j.txn_type = ?",
        Long.class,
        loanNo,
        type);
  }

  void expectFieldError(ResultActions result, String field) throws Exception {
    JsonNode details = body(result.andExpect(status().isBadRequest())).get("error").get("details");
    assertThat(details).extracting(d -> d.get("field").asText()).contains(field);
  }

  // ------------------------------------------------------------------ tests

  @Test
  void tv17_carryForwardSettlesTheOldLoanOutOfTheNewDisbursement() throws Exception {
    String old = create("daily", daily("20000.00", "24000.00"));
    pay(admin, old, "18000.00"); // O = 6,000: principal 2,000 + interest 4,000
    Map<String, Object> body = renewal("CARRY_FORWARD", "daily", daily("20000.00", "24000.00"));

    JsonNode p = body(preview(admin, old, body).andExpect(status().isOk())).get("data");
    assertThat(p.at("/oldLoan/totalOutstanding").asText()).isEqualTo("6000.00");
    assertThat(p.at("/oldLoan/principalOutstanding").asText()).isEqualTo("2000.00");
    assertThat(p.get("carriedForward").asText()).isEqualTo("6000.00");
    assertThat(p.get("netCash").asText()).isEqualTo("14000.00");
    assertThat(p.get("principalRecoveredViaRenewal").asText()).isEqualTo("2000.00");
    assertThat(p.get("interestRealizedViaRenewal").asText()).isEqualTo("4000.00");
    assertThat(p.at("/newLoan/totalPayable").asText()).isEqualTo("24000.00");

    UUID key = UUID.randomUUID();
    JsonNode r = body(renew(admin, old, body, key).andExpect(status().isCreated())).get("data");
    String newNo = r.at("/newLoan/loanNumber").asText();
    assertThat(r.at("/renewal/mode").asText()).isEqualTo("CARRY_FORWARD");
    assertThat(r.at("/renewal/renewalDate").asText()).isEqualTo(today.toString());
    assertThat(r.at("/renewal/oldOutstanding").asText()).isEqualTo("6000.00");
    assertThat(r.at("/renewal/carriedForwardAmount").asText()).isEqualTo("6000.00");
    assertThat(r.at("/renewal/netCashDisbursed").asText()).isEqualTo("14000.00");
    assertThat(r.at("/renewal/interestRealizedViaRenewal").asText()).isEqualTo("4000.00");
    assertThat(r.at("/oldLoan/status").asText()).isEqualTo("RENEWED");
    assertThat(r.at("/oldLoan/balances/totalOutstanding").asText()).isEqualTo("0.00");
    assertThat(r.at("/oldLoan/interestRecognized").asText()).isEqualTo("4000.00");
    assertThat(r.at("/newLoan/status").asText()).isEqualTo("ACTIVE");
    assertThat(r.at("/newLoan/principal").asText()).isEqualTo("20000.00");
    assertThat(r.at("/newLoan/disbursementDate").asText()).isEqualTo(today.toString());

    // One journal: the new receivable, the cash handed over and the old loan's settlement.
    assertThat(journal(old))
        .containsExactly(
            "1200:" + newNo + ":20000.00:0.00",
            "1000:-:0.00:14000.00",
            "1200:" + old + ":0.00:2000.00",
            "4000:" + old + ":0.00:4000.00");
    assertThat(journals(newNo, "DISBURSEMENT")).isZero();
    assertThat(balance(old, "1200")).isEqualByComparingTo("0.00");
    assertThat(balance(old, "4000")).isEqualByComparingTo("-4000.00");
    assertThat(balance(newNo, "1200")).isEqualByComparingTo("20000.00");

    // The settlement is a non-cash receipt on the old loan, referencing the new one.
    String receipt = r.at("/renewal/settlementReceiptNumber").asText();
    assertThat(
            jdbc.queryForMap(
                "SELECT method, amount, reference_no, outstanding_after FROM payments"
                    + " WHERE receipt_number = ?",
                receipt))
        .satisfies(m -> {
          assertThat(m.get("method")).isEqualTo("RENEWAL");
          assertThat((BigDecimal) m.get("amount")).isEqualByComparingTo("6000");
          assertThat(m.get("reference_no")).isEqualTo(newNo);
          assertThat((BigDecimal) m.get("outstanding_after")).isEqualByComparingTo("0");
        });
    call(post("/api/v1/collections/" + receipt + "/reverse")
            .with(bearer(admin))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(Map.of("reason", "Renewal entered by mistake"))))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("RENEWAL_SETTLEMENT_NOT_REVERSIBLE"));

    // Both loans link to the renewal; the old one cannot be renewed or collected again.
    call(get("/api/v1/renewals?loan=" + old).with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].newLoanNumber").value(newNo));
    call(get("/api/v1/renewals?loan=" + newNo + "&mode=CARRY_FORWARD").with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].oldLoanNumber").value(old));
    renew(admin, old, body, key).andExpect(status().isCreated());
    renew(admin, old, body, UUID.randomUUID())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("ALREADY_RENEWED"));
    collect(admin, old, "100.00", "CASH").andExpect(status().isUnprocessableEntity());
    assertThat(
            auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("LOAN", old).stream()
                .map(AuditLog::getAction))
        .contains("LOAN_RENEWED");
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
    assertRefused("append-only", "UPDATE loan_renewals SET reason = 'changed'");
    assertRefused(
        "cannot be reversed",
        "UPDATE payments SET status = 'REVERSED' WHERE receipt_number = ?",
        receipt);
  }

  @Test
  void tv18_carryForwardWithAnInterestWaiver() throws Exception {
    String old = create("daily", daily("20000.00", "24000.00"));
    pay(admin, old, "20000.00"); // principal recovered; O = 4,000 of interest
    Map<String, Object> body = renewal("CARRY_FORWARD", "daily", daily("20000.00", "24000.00"));
    body.put("interestWaiver", "4000.01");
    expectFieldError(preview(admin, old, body), "interestWaiver");
    body.put("interestWaiver", "1000.00");

    JsonNode r = renewed(old, body);
    String newNo = r.at("/newLoan/loanNumber").asText();
    assertThat(r.at("/renewal/waivedAmount").asText()).isEqualTo("1000.00");
    assertThat(r.at("/renewal/carriedForwardAmount").asText()).isEqualTo("3000.00");
    assertThat(r.at("/renewal/netCashDisbursed").asText()).isEqualTo("17000.00");
    assertThat(r.at("/oldLoan/interestWaived").asText()).isEqualTo("1000.00");
    assertThat(r.at("/oldLoan/balances/totalOutstanding").asText()).isEqualTo("0.00");
    assertThat(journal(old))
        .containsExactly(
            "1200:" + newNo + ":20000.00:0.00",
            "1000:-:0.00:17000.00",
            "4000:" + old + ":0.00:3000.00");

    // The waiver forgives the last five installments; the expected amounts never change.
    JsonNode rows =
        body(call(get("/api/v1/loans/" + old + "/installments").with(bearer(admin)))).get("data");
    for (int k = 115; k < 120; k++) {
      assertThat(rows.get(k).get("expected").asText()).isEqualTo("200.00");
      assertThat(rows.get(k).get("waived").asText()).isEqualTo("200.00");
      assertThat(rows.get(k).get("allocated").asText()).isEqualTo("0.00");
      assertThat(rows.get(k).get("status").asText()).isEqualTo("ADJUSTED");
    }
    assertThat(rows.get(114).get("waived").asText()).isEqualTo("0.00");
    assertThat(rows.get(114).get("allocated").asText()).isEqualTo("200.00");
    assertThat(
            jdbc.queryForObject(
                "SELECT a.type || ':' || a.amount || ':' || (a.renewal_id IS NOT NULL)"
                    + " FROM loan_adjustments a JOIN loan_accounts l ON l.id = a.loan_id"
                    + " WHERE l.loan_number = ?",
                String.class,
                old))
        .isEqualTo("INTEREST_WAIVER:1000.00:true");
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
    assertRefused("append-only", "DELETE FROM loan_adjustments");
    assertRefused(
        "waivers disagree",
        "UPDATE loan_installments SET waived_amount = 0, adjustment_reason = NULL,"
            + " settled_on = NULL WHERE seq = 120"
            + " AND loan_id = (SELECT id FROM loan_accounts WHERE loan_number = ?)",
        old);
  }

  @Test
  void settleAndNewNeedsAZeroBalanceAndDisbursesInCash() throws Exception {
    String old = create("daily", daily("20000.00", "24000.00"));
    pay(admin, old, "23000.00");
    Map<String, Object> body = renewal("SETTLE_AND_NEW", "daily", daily("30000.00", "36000.00"));
    renew(admin, old, body, UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("OUTSTANDING_NOT_SETTLED"));
    pay(admin, old, "1000.00");
    Map<String, Object> carry = renewal("CARRY_FORWARD", "daily", daily("30000.00", "36000.00"));
    renew(admin, old, carry, UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("NOTHING_TO_CARRY"));
    body.put("interestWaiver", "10.00");
    expectFieldError(preview(admin, old, body), "interestWaiver");
    body.remove("interestWaiver");

    JsonNode r = renewed(old, body);
    String newNo = r.at("/newLoan/loanNumber").asText();
    assertThat(r.at("/renewal/mode").asText()).isEqualTo("SETTLE_AND_NEW");
    assertThat(r.at("/renewal/carriedForwardAmount").asText()).isEqualTo("0.00");
    assertThat(r.at("/renewal/netCashDisbursed").asText()).isEqualTo("30000.00");
    assertThat(r.at("/renewal/settlementReceiptNumber").isNull()).isTrue();
    assertThat(r.at("/oldLoan/status").asText()).isEqualTo("RENEWED");
    assertThat(journal(old)).isEmpty();
    assertThat(journals(newNo, "DISBURSEMENT")).isEqualTo(1);
    assertThat(balance(newNo, "1200")).isEqualByComparingTo("30000.00");
    assertThat(balance(old, "1200")).isEqualByComparingTo("0.00");
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }

  @Test
  void aWeeklyLoanRenewsAsWeekly() throws Exception {
    String old = create("weekly", weekly("10000.00", "12000.00"));
    pay(admin, old, "5000.00"); // O = 7,000: principal 5,000 + interest 2,000
    expectFieldError(
        preview(admin, old, renewal("CARRY_FORWARD", "daily", daily("12000.00", "14400.00"))),
        "weekly");
    JsonNode r = renewed(old, renewal("CARRY_FORWARD", "weekly", weekly("12000.00", "14400.00")));
    String newNo = r.at("/newLoan/loanNumber").asText();
    assertThat(newNo).startsWith("WL-");
    assertThat(r.at("/newLoan/loanType").asText()).isEqualTo("WEEKLY");
    assertThat(r.at("/renewal/netCashDisbursed").asText()).isEqualTo("5000.00");
    assertThat(journal(old))
        .containsExactly(
            "1200:" + newNo + ":12000.00:0.00",
            "1000:-:0.00:5000.00",
            "1200:" + old + ":0.00:5000.00",
            "4000:" + old + ":0.00:2000.00");
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }

  @Test
  void theNewLoanTermsAndTheCallerAreChecked() throws Exception {
    String old = create("daily", daily("20000.00", "24000.00"));
    String receipt = pay(mine, old, "18000.00");

    preview(mine, old, renewal("CARRY_FORWARD", "daily", daily("20000.00", "24000.00")))
        .andExpect(status().isForbidden());
    renew(
            mine,
            old,
            renewal("CARRY_FORWARD", "daily", daily("20000.00", "24000.00")),
            UUID.randomUUID())
        .andExpect(status().isForbidden());
    Map<String, Object> none = renewal("CARRY_FORWARD", "daily", daily("20000.00", "24000.00"));
    none.remove("daily");
    expectFieldError(preview(admin, old, none), "daily");
    expectFieldError(
        preview(admin, old, renewal("CARRY_FORWARD", "daily", daily("5999.00", "7000.00"))),
        "daily.principal");
    Map<String, Object> otherCustomer = daily("20000.00", "24000.00");
    otherCustomer.put("customerId", createCustomer("Someone Else").getPublicId().toString());
    expectFieldError(
        preview(admin, old, renewal("CARRY_FORWARD", "daily", otherCustomer)), "daily.customerId");
    Map<String, Object> yesterday = daily("20000.00", "24000.00");
    yesterday.put("disbursementDate", today.minusDays(1).toString());
    expectFieldError(
        preview(admin, old, renewal("CARRY_FORWARD", "daily", yesterday)),
        "daily.disbursementDate");
    Map<String, Object> badTerms = daily("20000.00", "24000.00");
    badTerms.put("installmentCount", 0);
    expectFieldError(
        preview(admin, old, renewal("CARRY_FORWARD", "daily", badTerms)), "daily.installmentCount");

    // A waiting reversal request must be decided first.
    call(postJson(
                "/api/v1/collections/" + receipt + "/reversal-requests",
                toJson(Map.of("reason", "Typed the wrong amount")))
            .bearer(mine))
        .andExpect(status().isCreated());
    renew(
            admin,
            old,
            renewal("CARRY_FORWARD", "daily", daily("20000.00", "24000.00")),
            UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("PENDING_REVERSAL_REQUEST"));

    // RENEWAL is not a method a collection can use.
    expectFieldError(collect(admin, old, "100.00", "RENEWAL"), "method");
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }
}
