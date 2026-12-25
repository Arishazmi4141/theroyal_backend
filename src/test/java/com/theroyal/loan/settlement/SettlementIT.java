package com.theroyal.loan.settlement;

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
 * Settlement, interest waivers, write-off and closure (spec §11-12): TV-19 and TV-20 through the
 * API, the ledger and adjustment records, the database guards and who may do what.
 */
class SettlementIT extends IntegrationTest {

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
    customer = createCustomer("Sunita Verma");
    assign(collector, customer);
    mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);
  }

  // ------------------------------------------------------------------ helpers

  Map<String, Object> daily() {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("customerId", customer.getPublicId().toString());
    body.put("principal", "20000.00");
    body.put("inputMode", "TOTAL");
    body.put("totalPayable", "24000.00");
    body.put("installmentCount", 120);
    body.put("disbursementMethod", "CASH");
    return body;
  }

  String create(Map<String, Object> body) throws Exception {
    return body(call(post("/api/v1/loans/daily")
                .with(bearer(admin))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(toJson(body)))
            .andExpect(status().isCreated()))
        .at("/data/loanNumber")
        .asText();
  }

  ResultActions collect(String token, String loanNo, String amount) throws Exception {
    return call(
        post("/api/v1/collections")
            .with(bearer(token))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(Map.of("loanNumber", loanNo, "amount", amount, "method", "CASH"))));
  }

  String pay(String token, String loanNo, String amount) throws Exception {
    return body(collect(token, loanNo, amount).andExpect(status().isCreated()))
        .at("/data/receipt/receiptNumber")
        .asText();
  }

  ResultActions action(String token, String loanNo, String path, Object body, UUID key)
      throws Exception {
    var request =
        post("/api/v1/loans/" + loanNo + "/" + path)
            .with(bearer(token))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body));
    if (key != null) {
      request.header("Idempotency-Key", key.toString());
    }
    return call(request);
  }

  ResultActions settle(String token, String loanNo, Map<String, Object> body, UUID key)
      throws Exception {
    return action(token, loanNo, "settle", body, key);
  }

  Map<String, Object> settlement(String amount, boolean close) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("amount", amount);
    body.put("method", "UPI");
    body.put("referenceNo", "UTR" + unique(8));
    body.put("reason", "Customer settles early with a final payment");
    body.put("close", close);
    return body;
  }

  ResultActions writeOff(String token, String loanNo, UUID key) throws Exception {
    return action(
        token, loanNo, "write-off", Map.of("reason", "Customer left the city, unreachable"), key);
  }

  ResultActions waive(String token, String loanNo, String amount) throws Exception {
    return action(
        token,
        loanNo,
        "waivers",
        Map.of("amount", amount, "reason", "Hardship after a family illness"),
        UUID.randomUUID());
  }

  ResultActions close(String token, String loanNo, String note) throws Exception {
    return action(token, loanNo, "close", note == null ? Map.of() : Map.of("note", note), null);
  }

  JsonNode quote(String loanNo, String amount) throws Exception {
    return body(call(get("/api/v1/loans/"
                    + loanNo
                    + "/settlement-quote"
                    + (amount == null ? "" : "?amount=" + amount))
                .with(bearer(admin)))
            .andExpect(status().isOk()))
        .get("data");
  }

  JsonNode loan(String loanNo) throws Exception {
    return body(call(get("/api/v1/loans/" + loanNo).with(bearer(admin)))).get("data");
  }

  /** Journal lines of one type on a loan, as "code:loanNo:debit:credit" ("-" for no loan). */
  List<String> journal(String loanNo, String type) {
    return jdbc.queryForList(
        "SELECT a.code || ':' || coalesce(l.loan_number, '-') || ':' || e.debit || ':' || e.credit"
            + " FROM ledger_entries e JOIN ledger_accounts a ON a.id = e.account_id"
            + " JOIN ledger_journals j ON j.id = e.journal_id"
            + " LEFT JOIN loan_accounts l ON l.id = e.loan_id"
            + " WHERE j.txn_type = ?"
            + " AND j.loan_id = (SELECT id FROM loan_accounts WHERE loan_number = ?)"
            + " ORDER BY e.id",
        String.class,
        type,
        loanNo);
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

  List<String> adjustments(String loanNo) {
    return jdbc.queryForList(
        "SELECT a.type || ':' || a.amount FROM loan_adjustments a"
            + " JOIN loan_accounts l ON l.id = a.loan_id WHERE l.loan_number = ? ORDER BY a.id",
        String.class,
        loanNo);
  }

  long payments(String loanNo) {
    return jdbc.queryForObject(
        "SELECT count(*) FROM payments p JOIN loan_accounts l ON l.id = p.loan_id"
            + " WHERE l.loan_number = ?",
        Long.class,
        loanNo);
  }

  List<String> actions(String loanNo) {
    return auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("LOAN", loanNo).stream()
        .map(AuditLog::getAction)
        .toList();
  }

  // ------------------------------------------------------------------ tests

  @Test
  void tv19_earlySettlementWaivesTheRestThenTheAdminCloses() throws Exception {
    String no = create(daily());
    pay(admin, no, "22000.00"); // principal recovered, 2,000 of interest owed

    JsonNode q = quote(no, null);
    assertThat(q.get("totalOutstanding").asText()).isEqualTo("2000.00");
    assertThat(q.get("principalOutstanding").asText()).isEqualTo("0.00");
    assertThat(q.get("interestOutstanding").asText()).isEqualTo("2000.00");
    assertThat(q.get("proposal").isNull()).isTrue();
    JsonNode p = quote(no, "1500.00").get("proposal");
    assertThat(p.get("interestPortion").asText()).isEqualTo("1500.00");
    assertThat(p.get("discount").asText()).isEqualTo("500.00");
    assertThat(p.get("writeOffRequired").asText()).isEqualTo("0.00");
    assertThat(p.get("settlesInFull").asBoolean()).isTrue();
    assertThat(p.get("summary").asText()).contains("Waives ₹500.00 of interest");

    close(admin, no, null)
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("CLOSURE_NOT_ALLOWED"));

    UUID key = UUID.randomUUID();
    Map<String, Object> body = settlement("1500.00", false);
    JsonNode r =
        body(settle(admin, no, body, key)
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replayed", "false")))
            .get("data");
    assertThat(r.get("interestPortion").asText()).isEqualTo("1500.00");
    assertThat(r.get("discount").asText()).isEqualTo("500.00");
    assertThat(r.get("writeOffRequired").asText()).isEqualTo("0.00");
    assertThat(r.get("closed").asBoolean()).isFalse();
    assertThat(r.at("/receipt/amount").asText()).isEqualTo("1500.00");
    assertThat(r.at("/loan/status").asText()).isEqualTo("ACTIVE");
    assertThat(r.at("/loan/readyToClose").asBoolean()).isTrue();
    assertThat(r.at("/loan/interestWaived").asText()).isEqualTo("500.00");
    assertThat(r.at("/loan/interestRecognized").asText()).isEqualTo("3500.00");
    assertThat(r.at("/loan/balances/totalOutstanding").asText()).isEqualTo("0.00");
    settle(admin, no, body, key)
        .andExpect(status().isOk())
        .andExpect(header().string("Idempotent-Replayed", "true"));
    assertThat(payments(no)).isEqualTo(2);

    // The discount forgives the end of the contract: 120, 119 and half of 118.
    JsonNode rows =
        body(call(get("/api/v1/loans/" + no + "/installments").with(bearer(admin)))).get("data");
    assertThat(rows.get(119).get("waived").asText()).isEqualTo("200.00");
    assertThat(rows.get(119).get("status").asText()).isEqualTo("ADJUSTED");
    assertThat(rows.get(118).get("waived").asText()).isEqualTo("200.00");
    assertThat(rows.get(117).get("waived").asText()).isEqualTo("100.00");
    assertThat(rows.get(117).get("allocated").asText()).isEqualTo("100.00");
    assertThat(rows.get(116).get("waived").asText()).isEqualTo("0.00");
    assertThat(adjustments(no)).containsExactly("SETTLEMENT_DISCOUNT:500.00");
    assertThat(balance(no, "1200")).isEqualByComparingTo("0");
    assertThat(balance(no, "4000")).isEqualByComparingTo("-3500.00");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM notifications WHERE type = 'READY_TO_CLOSE' AND title LIKE ?",
                Long.class,
                "%" + no + " is fully settled"))
        .isPositive();

    JsonNode closed =
        body(close(admin, no, "Settled with a ₹500 discount").andExpect(status().isOk()))
            .get("data");
    assertThat(closed.get("status").asText()).isEqualTo("CLOSED");
    assertThat(closed.get("readyToClose").asBoolean()).isFalse();
    assertThat(closed.get("closedAt").isNull()).isFalse();
    assertThat(closed.get("closureNote").asText()).isEqualTo("Settled with a ₹500 discount");
    assertThat(actions(no)).contains("LOAN_SETTLED", "LOAN_CLOSED");

    // A closed loan takes nothing more.
    close(admin, no, null)
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("CLOSURE_NOT_ALLOWED"));
    collect(admin, no, "100.00").andExpect(status().isUnprocessableEntity());
    waive(admin, no, "1.00")
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("LOAN_NOT_ACTIVE"));
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
    assertRefused(
        "cannot change from CLOSED to ACTIVE",
        "UPDATE loan_accounts SET status = 'ACTIVE' WHERE loan_number = ?",
        no);
    assertRefused(
        "ck_loan_ready_to_close",
        "UPDATE loan_accounts SET ready_to_close = true WHERE loan_number = ?",
        no);
    assertRefused(
        "ck_loan_closed_fields",
        "UPDATE loan_accounts SET closed_at = NULL WHERE loan_number = ?",
        no);
  }

  @Test
  void tv20_settlementBelowPrincipalNeedsAWriteOff() throws Exception {
    String no = create(daily());
    pay(admin, no, "16000.00"); // principal 4,000 + interest 4,000 owed

    JsonNode p = quote(no, "3000.00").get("proposal");
    assertThat(p.get("principalPortion").asText()).isEqualTo("3000.00");
    assertThat(p.get("writeOffRequired").asText()).isEqualTo("1000.00");
    assertThat(p.get("interestWaivedByWriteOff").asText()).isEqualTo("4000.00");
    assertThat(p.get("settlesInFull").asBoolean()).isFalse();

    // Settling and closing at once is refused before anything is saved.
    settle(admin, no, settlement("3000.00", true), UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("PRINCIPAL_SHORTFALL_REQUIRES_WRITEOFF"));
    assertThat(payments(no)).isEqualTo(1);

    JsonNode r =
        body(settle(admin, no, settlement("3000.00", false), UUID.randomUUID())
                .andExpect(status().isOk()))
            .get("data");
    assertThat(r.get("writeOffRequired").asText()).isEqualTo("1000.00");
    assertThat(r.get("discount").asText()).isEqualTo("0.00");
    assertThat(r.at("/loan/balances/totalOutstanding").asText()).isEqualTo("5000.00");
    assertThat(r.at("/loan/readyToClose").asBoolean()).isFalse();
    close(admin, no, null)
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("CLOSURE_NOT_ALLOWED"))
        .andExpect(
            jsonPath("$.error.message").value(org.hamcrest.Matchers.containsString("write")));
    waive(admin, no, "4000.01")
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("WAIVER_EXCEEDS_INTEREST"));

    UUID key = UUID.randomUUID();
    JsonNode w = body(writeOff(admin, no, key).andExpect(status().isOk())).get("data");
    assertThat(w.get("principalWrittenOff").asText()).isEqualTo("1000.00");
    assertThat(w.get("interestWaived").asText()).isEqualTo("4000.00");
    assertThat(w.at("/loan/status").asText()).isEqualTo("WRITTEN_OFF");
    assertThat(w.at("/loan/writtenOffAt").isNull()).isFalse();
    assertThat(w.at("/loan/principalWrittenOff").asText()).isEqualTo("1000.00");
    assertThat(w.at("/loan/principalOutstanding").asText()).isEqualTo("0.00");
    assertThat(w.at("/loan/interestOutstanding").asText()).isEqualTo("0.00");
    assertThat(w.at("/loan/balances/totalOutstanding").asText()).isEqualTo("0.00");
    assertThat(w.at("/loan/balances/arrears").asText()).isEqualTo("0.00");
    assertThat(w.at("/loan/balances/delinquencyState").asText()).isEqualTo("CURRENT");
    assertThat(journal(no, "WRITE_OFF"))
        .containsExactly("5100:" + no + ":1000.00:0.00", "1200:" + no + ":0.00:1000.00");
    assertThat(balance(no, "1200")).isEqualByComparingTo("0");
    assertThat(adjustments(no)).containsExactly("INTEREST_WAIVER:4000.00", "WRITE_OFF:1000.00");
    assertThat(actions(no)).contains("LOAN_SETTLED", "LOAN_WRITTEN_OFF");

    writeOff(admin, no, key)
        .andExpect(status().isOk())
        .andExpect(header().string("Idempotent-Replayed", "true"));
    writeOff(admin, no, UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("LOAN_NOT_ACTIVE"));
    collect(admin, no, "100.00").andExpect(status().isUnprocessableEntity());
    close(admin, no, null).andExpect(status().isUnprocessableEntity());

    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
    assertRefused(
        "cannot change from WRITTEN_OFF to ACTIVE",
        "UPDATE loan_accounts SET status = 'ACTIVE' WHERE loan_number = ?",
        no);
    assertRefused(
        "write-off disagrees",
        "INSERT INTO loan_adjustments (public_id, loan_id, type, amount, reason, approved_by)"
            + " SELECT gen_random_uuid(), id, 'WRITE_OFF', 1, 'extra', written_off_by"
            + " FROM loan_accounts WHERE loan_number = ?",
        no);
    assertRefused(
        "ck_loan_written_off_fields",
        "UPDATE loan_accounts SET written_off_by = NULL WHERE loan_number = ?",
        no);
  }

  @Test
  void interestWaiverThenClosureAndTheRulesAroundThem() throws Exception {
    String no = create(daily());
    pay(admin, no, "20000.00"); // principal recovered, 4,000 of interest owed

    waive(admin, no, "4000.01")
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("WAIVER_EXCEEDS_INTEREST"));
    JsonNode w = body(waive(admin, no, "1000.00").andExpect(status().isOk())).get("data");
    assertThat(w.get("waived").asText()).isEqualTo("1000.00");
    assertThat(w.at("/loan/interestOutstanding").asText()).isEqualTo("3000.00");
    assertThat(w.at("/loan/readyToClose").asBoolean()).isFalse();
    writeOff(admin, no, UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("NO_PRINCIPAL_OUTSTANDING"));

    // Collector pays the last 100 and asks to reverse it: the closure waits for the decision.
    waive(admin, no, "2900.00").andExpect(status().isOk());
    String receipt = pay(mine, no, "100.00");
    String requestId =
        body(call(postJson(
                        "/api/v1/collections/" + receipt + "/reversal-requests",
                        toJson(Map.of("reason", "Entered on the wrong customer")))
                    .bearer(mine))
                .andExpect(status().isCreated()))
            .at("/data/id")
            .asText();
    assertThat(quote(no, null).get("pendingReversalRequest").asBoolean()).isTrue();
    close(admin, no, null)
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("PENDING_REVERSAL_REQUEST"));
    call(postJson(
                "/api/v1/reversal-requests/" + requestId + "/reject",
                toJson(Map.of("note", "Checked with the customer: correct")))
            .bearer(admin))
        .andExpect(status().isOk());

    assertThat(body(close(admin, no, null).andExpect(status().isOk())).at("/data/status").asText())
        .isEqualTo("CLOSED");
    assertThat(adjustments(no))
        .containsExactly("INTEREST_WAIVER:1000.00", "INTEREST_WAIVER:2900.00");
    assertThat(actions(no)).contains("INTEREST_WAIVED", "LOAN_CLOSED");
  }

  @Test
  void onlyAdminsWithTheLoanTypePermissionMayEndALoan() throws Exception {
    String no = create(daily());

    // Collectors: 403 on every action, even on their own customer's loan.
    call(get("/api/v1/loans/" + no + "/settlement-quote").with(bearer(mine)))
        .andExpect(status().isForbidden());
    settle(mine, no, settlement("100.00", false), UUID.randomUUID())
        .andExpect(status().isForbidden());
    waive(mine, no, "100.00").andExpect(status().isForbidden());
    writeOff(mine, no, UUID.randomUUID()).andExpect(status().isForbidden());
    close(mine, no, null).andExpect(status().isForbidden());

    // Validation and missing loans.
    call(get("/api/v1/loans/DL-1999-99999/settlement-quote").with(bearer(admin)))
        .andExpect(status().isNotFound());
    writeOff(admin, no, null).andExpect(status().isBadRequest());
    Map<String, Object> shortReason = settlement("100.00", false);
    shortReason.put("reason", "no");
    settle(admin, no, shortReason, UUID.randomUUID())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("reason"));
    Map<String, Object> renewalMethod = settlement("100.00", false);
    renewalMethod.put("method", "RENEWAL");
    settle(admin, no, renewalMethod, UUID.randomUUID())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("method"));
    settle(admin, no, settlement("24000.01", false), UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("PAYMENT_EXCEEDS_OUTSTANDING"));
    call(get("/api/v1/loans/" + no + "/settlement-quote?amount=0").with(bearer(admin)))
        .andExpect(status().isBadRequest());
    assertThat(payments(no)).isZero();

    // A fresh loan can be written off whole: all of the principal, all of the interest.
    JsonNode w =
        body(writeOff(admin, no, UUID.randomUUID()).andExpect(status().isOk())).get("data");
    assertThat(w.get("principalWrittenOff").asText()).isEqualTo("20000.00");
    assertThat(w.get("interestWaived").asText()).isEqualTo("4000.00");
    assertThat(loan(no).get("status").asText()).isEqualTo("WRITTEN_OFF");
  }

  /** Days after a loan ended are no one's target (D-107). */
  @Test
  void endedLoansLeaveTheCollectorsTarget() throws Exception {
    Map<String, Object> body = daily();
    body.put("disbursementDate", today.minusDays(20).toString());
    body.put("acknowledgedWarnings", List.of("BACKDATED_DISBURSEMENT"));
    String no = create(body); // installments from today - 19
    jdbc.update(
        "UPDATE employee_customer_assignments SET valid_from = ? WHERE customer_id = ?",
        java.sql.Date.valueOf(today.minusDays(30)),
        customer.getId());
    String period = "?from=" + today.minusDays(19) + "&to=" + today;

    assertThat(target(period)).isEqualTo("4000.00"); // 20 days × 200
    writeOff(admin, no, UUID.randomUUID()).andExpect(status().isOk());
    assertThat(target(period)).isEqualTo("4000.00"); // written off today: every day counted
    jdbc.update(
        "UPDATE loan_accounts SET written_off_at = written_off_at - interval '10 days'"
            + " WHERE loan_number = ?",
        no);
    assertThat(target(period)).isEqualTo("2000.00"); // only the 10 days up to the write-off
  }

  String target(String period) throws Exception {
    JsonNode perf =
        body(call(get("/api/v1/employees/performance" + period).with(bearer(admin)))
                .andExpect(status().isOk()))
            .get("data");
    for (JsonNode r : perf.get("rows")) {
      if (r.get("employeeCode").asText().equals(collector.getEmployeeCode())) {
        return r.get("target").asText();
      }
    }
    throw new AssertionError("collector not in the performance rows");
  }
}
