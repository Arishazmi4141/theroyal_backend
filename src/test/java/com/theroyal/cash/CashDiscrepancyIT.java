package com.theroyal.cash;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.customer.entity.Customer;
import com.theroyal.employee.entity.Employee;
import com.theroyal.support.IntegrationTest;
import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Handover differences (owner decision Q-15): a shortage or excess is recorded as a pending
 * discrepancy, carried into the next handover, resolved by the admin with remarks, and never posts
 * an income, expense or recovery entry.
 */
class CashDiscrepancyIT extends IntegrationTest {

  @Autowired Clock clock;

  String admin;
  LocalDate today;

  @BeforeEach
  void setUp() throws Exception {
    admin = adminToken();
    today = LocalDate.now(clock);
  }

  // ------------------------------------------------------------------ helpers

  ResultActions send(String token, String path, Object body) throws Exception {
    return call(
        post(path)
            .with(bearer(token))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body)));
  }

  JsonNode data(ResultActions result) throws Exception {
    return body(result).get("data");
  }

  /** A collector with one daily loan to collect on; returns the loan number. */
  String loanFor(Employee collector) throws Exception {
    Customer customer = createCustomer("Discrepancy Customer");
    assign(collector, customer);
    Map<String, Object> loan = new LinkedHashMap<>();
    loan.put("customerId", customer.getPublicId().toString());
    loan.put("principal", "20000.00");
    loan.put("inputMode", "TOTAL");
    loan.put("totalPayable", "24000.00");
    loan.put("installmentCount", 120);
    loan.put("disbursementMethod", "CASH");
    return data(send(admin, "/api/v1/loans/daily", loan).andExpect(status().isCreated()))
        .get("loanNumber")
        .asText();
  }

  void collect(String token, String loanNo, String amount) throws Exception {
    Map<String, Object> pay = new LinkedHashMap<>();
    pay.put("loanNumber", loanNo);
    pay.put("amount", amount);
    pay.put("method", "CASH");
    send(token, "/api/v1/collections", pay).andExpect(status().isCreated());
  }

  JsonNode handover(Employee collector, String amount, String... acknowledged) throws Exception {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("employeeId", collector.getPublicId().toString());
    body.put("amount", amount);
    body.put("acknowledgedWarnings", List.of(acknowledged));
    return data(send(admin, "/api/v1/cash/handovers", body).andExpect(status().isCreated()));
  }

  JsonNode preview(Employee collector, String amount) throws Exception {
    return data(
        call(get("/api/v1/cash/handovers/preview?employeeId="
                    + collector.getPublicId()
                    + "&amount="
                    + amount)
                .with(bearer(admin)))
            .andExpect(status().isOk()));
  }

  JsonNode position(Employee collector) throws Exception {
    JsonNode positions = data(call(get("/api/v1/cash/positions").with(bearer(admin))));
    return StreamSupport.stream(positions.get("employees").spliterator(), false)
        .filter(e -> e.get("employeeCode").asText().equals(collector.getEmployeeCode()))
        .findFirst()
        .orElseThrow();
  }

  JsonNode discrepancy(String id) throws Exception {
    return data(
        call(get("/api/v1/cash/discrepancies/" + id).with(bearer(admin)))
            .andExpect(status().isOk()));
  }

  long ledgerLinesOutsideCash() {
    return jdbc.queryForObject(
        "SELECT count(*) FROM ledger_entries le JOIN ledger_journals j ON j.id = le.journal_id"
            + " JOIN ledger_accounts a ON a.id = le.account_id"
            + " WHERE j.txn_type = 'CASH_HANDOVER' AND a.code NOT IN ('1000', '1100')"
            + " AND a.parent_code IS DISTINCT FROM '1010'",
        Long.class);
  }

  // ------------------------------------------------------------------ tests

  @Test
  void shortagesAreCarriedResolvedAndNeverPosted() throws Exception {
    Employee collector = createEmployee();
    String mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);
    String loanNo = loanFor(collector);
    collect(mine, loanNo, "1000.00");

    // Preview: ₹1,000 in hand, ₹700 handed over leaves a ₹300 shortage.
    JsonNode p1 = preview(collector, "700.00");
    assertThat(p1.get("inHand").asText()).isEqualTo("1000.00");
    assertThat(p1.get("acceptedDifference").asText()).isEqualTo("0.00");
    assertThat(p1.get("shouldHandOver").asText()).isEqualTo("1000.00");
    assertThat(p1.at("/difference/kind").asText()).isEqualTo("SHORTAGE");
    assertThat(p1.at("/difference/amount").asText()).isEqualTo("300.00");
    assertThat(p1.at("/warnings/0/code").asText()).isEqualTo("HANDOVER_SHORTAGE");
    assertThat(p1.get("supersedes").isNull()).isTrue();
    assertThat(preview(collector, "1000.00").get("warnings").size()).isZero();
    call(get("/api/v1/cash/handovers/preview?employeeId=" + collector.getPublicId() + "&amount=0")
            .with(bearer(admin)))
        .andExpect(status().isBadRequest());
    call(get("/api/v1/cash/handovers/preview?employeeId="
                + collector.getPublicId()
                + "&amount=1.005")
            .with(bearer(admin)))
        .andExpect(status().isBadRequest());
    call(get("/api/v1/cash/handovers/preview?employeeId=" + collector.getPublicId() + "&amount=10")
            .with(bearer(mine)))
        .andExpect(status().isForbidden());

    long otherLinesBefore = ledgerLinesOutsideCash();
    JsonNode h1 = handover(collector, "700.00", "HANDOVER_SHORTAGE");
    String d1 = h1.at("/discrepancy/id").asText();
    assertThat(h1.at("/discrepancy/kind").asText()).isEqualTo("SHORTAGE");
    assertThat(h1.at("/discrepancy/amount").asText()).isEqualTo("300.00");
    assertThat(position(collector).get("inHand").asText()).isEqualTo("300.00");

    // Next day's collections; ₹500 handed over: the open ₹300 is carried, not counted twice.
    collect(mine, loanNo, "500.00");
    JsonNode p2 = preview(collector, "500.00");
    assertThat(p2.get("inHand").asText()).isEqualTo("800.00");
    assertThat(p2.at("/difference/amount").asText()).isEqualTo("300.00");
    assertThat(p2.at("/supersedes/id").asText()).isEqualTo(d1);
    JsonNode h2 = handover(collector, "500.00", "HANDOVER_SHORTAGE");
    String d2 = h2.at("/discrepancy/id").asText();
    assertThat(h2.at("/discrepancy/amount").asText()).isEqualTo("300.00");
    JsonNode old = discrepancy(d1);
    assertThat(old.get("status").asText()).isEqualTo("SUPERSEDED");
    assertThat(old.get("supersededBy").asText()).isEqualTo(h2.get("movementNo").asText());
    assertThat(old.at("/handover/inHand").asText()).isEqualTo("1000.00");
    assertThat(old.at("/handover/amount").asText()).isEqualTo("700.00");
    JsonNode pos = position(collector);
    assertThat(pos.at("/pendingDiscrepancy/id").asText()).isEqualTo(d2);
    assertThat(pos.at("/pendingDiscrepancy/amount").asText()).isEqualTo("300.00");
    call(get("/api/v1/me/cash").with(bearer(mine)))
        .andExpect(jsonPath("$.data.pendingDiscrepancy.kind").value("SHORTAGE"))
        .andExpect(jsonPath("$.data.pendingDiscrepancy.amount").value("300.00"))
        .andExpect(
            jsonPath("$.data.pendingDiscrepancy.movementNo").value(h2.get("movementNo").asText()));
    JsonNode pending =
        data(
            call(get("/api/v1/cash/discrepancies?status=PENDING&employee="
                        + collector.getPublicId())
                    .with(bearer(admin)))
                .andExpect(status().isOk()));
    assertThat(pending.size()).isEqualTo(1);
    assertThat(pending.at("/0/id").asText()).isEqualTo(d2);

    // The day's reconciliation shows what the last handover left: one ₹300 shortage.
    JsonNode day = data(call(get("/api/v1/cash/reconciliation?date=" + today).with(bearer(admin))));
    JsonNode row =
        StreamSupport.stream(day.get("employees").spliterator(), false)
            .filter(e -> e.get("employeeCode").asText().equals(collector.getEmployeeCode()))
            .findFirst()
            .orElseThrow();
    assertThat(row.get("shortage").asText()).isEqualTo("300.00");
    assertThat(row.get("excess").asText()).isEqualTo("0.00");
    assertThat(row.get("handovers").asInt()).isEqualTo(2);

    // Resolving: remarks required, collectors may not, unknown ids 404, only once.
    String resolve = "/api/v1/cash/discrepancies/" + d2 + "/resolve";
    call(post(resolve)
            .with(bearer(admin))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"remarks\":\"ok\"}"))
        .andExpect(status().isBadRequest());
    call(post(resolve)
            .with(bearer(mine))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"remarks\":\"Lost on the way\"}"))
        .andExpect(status().isForbidden());
    call(post("/api/v1/cash/discrepancies/" + UUID.randomUUID() + "/resolve")
            .with(bearer(admin))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"remarks\":\"Lost on the way\"}"))
        .andExpect(status().isNotFound());
    JsonNode resolved =
        data(
            call(post(resolve)
                    .with(bearer(admin))
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"remarks\":\"  Lost on the way; recovered from salary  \"}"))
                .andExpect(status().isOk()));
    assertThat(resolved.get("status").asText()).isEqualTo("RESOLVED");
    assertThat(resolved.get("remarks").asText())
        .isEqualTo("Lost on the way; recovered from salary");
    assertThat(resolved.get("closedBy").isNull()).isFalse();
    call(post(resolve)
            .with(bearer(admin))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"remarks\":\"Lost on the way\"}"))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("DISCREPANCY_NOT_PENDING"));
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM audit_logs WHERE action = 'CASH_DISCREPANCY_RESOLVED'"
                    + " AND entity_type = 'CASH_DISCREPANCY' AND entity_id = ?",
                Long.class,
                d2))
        .isEqualTo(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM notifications WHERE user_id = ? AND title = ?",
                Long.class,
                collector.getUser().getId(),
                "Cash difference resolved: " + h2.get("movementNo").asText()))
        .isEqualTo(1);

    // The resolved ₹300 stays on the books but is accepted: the next full handover is clean.
    pos = position(collector);
    assertThat(pos.get("inHand").asText()).isEqualTo("300.00");
    assertThat(pos.get("acceptedDifference").asText()).isEqualTo("300.00");
    assertThat(pos.get("shouldHandOver").asText()).isEqualTo("0.00");
    assertThat(pos.get("pendingDiscrepancy").isNull()).isTrue();
    collect(mine, loanNo, "400.00");
    JsonNode h3 = handover(collector, "400.00");
    assertThat(h3.get("discrepancy").isNull()).isTrue();
    assertThat(h3.get("expectedAmount").asText()).isEqualTo("700.00");
    assertThat(h3.get("acceptedDifference").asText()).isEqualTo("300.00");

    // Nothing but cash accounts was ever touched by these handovers (no income/expense/recovery).
    assertThat(ledgerLinesOutsideCash()).isEqualTo(otherLinesBefore);
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM ledger_journals j JOIN cash_movements m"
                    + " ON m.id = j.cash_movement_id WHERE m.employee_id = ?"
                    + " AND j.txn_type <> 'CASH_HANDOVER'",
                Long.class,
                collector.getId()))
        .isZero();

    // The summary and filters.
    JsonNode summary = data(call(get("/api/v1/cash/discrepancies/summary").with(bearer(admin))));
    assertThat(new java.math.BigDecimal(summary.get("acceptedShortage").asText()))
        .isGreaterThanOrEqualTo(new java.math.BigDecimal("300.00"));
    JsonNode all =
        data(
            call(get("/api/v1/cash/discrepancies?employee="
                        + collector.getPublicId()
                        + "&sort=amount,asc")
                    .with(bearer(admin)))
                .andExpect(status().isOk()));
    assertThat(all.size()).isEqualTo(2);
    call(get("/api/v1/cash/discrepancies?status=OPEN").with(bearer(admin)))
        .andExpect(status().isBadRequest());
    call(get("/api/v1/cash/discrepancies?sort=employee").with(bearer(admin)))
        .andExpect(status().isBadRequest());
    call(get("/api/v1/cash/discrepancies").with(bearer(mine))).andExpect(status().isForbidden());

    // Database guards.
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
    assertRefused(
        "change only once",
        "UPDATE cash_discrepancies SET remarks = 'edited' WHERE public_id = ?::uuid",
        d2);
    assertRefused("append-only", "DELETE FROM cash_discrepancies WHERE public_id = ?::uuid", d2);
    assertRefused(
        "does not match handover",
        "INSERT INTO cash_discrepancies (movement_id, employee_id, kind, amount, created_by)"
            + " SELECT id, employee_id, 'SHORTAGE', 5, created_by FROM cash_movements"
            + " WHERE movement_no = ?",
        h3.get("movementNo").asText());
    assertRefused(
        "does not match the books",
        "INSERT INTO cash_movements (movement_no, type, amount, movement_date, from_account_id,"
            + " to_account_id, employee_id, expected_amount, accepted_difference, created_by)"
            + " SELECT 'CM-T-9', 'HANDOVER', 1, current_date, from_account_id, to_account_id,"
            + " employee_id, 999, 0, created_by FROM cash_movements WHERE movement_no = ?",
        h3.get("movementNo").asText());
  }

  @Test
  void anExcessTakesCashInHandBelowZeroAndAReversalCancelsIt() throws Exception {
    Employee collector = createEmployee();
    String mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);
    String loanNo = loanFor(collector);
    collect(mine, loanNo, "200.00");

    Map<String, Object> body = new LinkedHashMap<>();
    body.put("employeeId", collector.getPublicId().toString());
    body.put("amount", "250.00");
    send(admin, "/api/v1/cash/handovers", body)
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("WARNINGS_NOT_ACKNOWLEDGED"));
    JsonNode p = preview(collector, "250.00");
    assertThat(p.at("/difference/kind").asText()).isEqualTo("EXCESS");
    assertThat(p.at("/difference/amount").asText()).isEqualTo("50.00");
    assertThat(p.at("/warnings/0/code").asText()).isEqualTo("HANDOVER_EXCESS");

    body.put("acknowledgedWarnings", List.of("HANDOVER_EXCESS"));
    body.put("differenceReason", "Includes a collection not entered yet");
    JsonNode h = data(send(admin, "/api/v1/cash/handovers", body).andExpect(status().isCreated()));
    String id = h.at("/discrepancy/id").asText();
    assertThat(h.at("/discrepancy/kind").asText()).isEqualTo("EXCESS");
    assertThat(h.get("differenceReason").asText())
        .isEqualTo("Includes a collection not entered yet");
    String inHandCode =
        jdbc.queryForObject(
            "SELECT code FROM ledger_accounts WHERE employee_id = ?",
            String.class,
            collector.getId());
    assertThat(
            jdbc.queryForList(
                "SELECT a.code || ':' || le.debit || ':' || le.credit FROM ledger_entries le"
                    + " JOIN ledger_accounts a ON a.id = le.account_id"
                    + " JOIN ledger_journals j ON j.id = le.journal_id"
                    + " WHERE j.journal_no = ? ORDER BY le.debit DESC",
                String.class,
                h.get("journalNo").asText()))
        .containsExactly("1000:250.00:0.00", inHandCode + ":0.00:250.00");
    assertThat(position(collector).get("inHand").asText()).isEqualTo("-50.00");
    call(get("/api/v1/me/cash").with(bearer(mine)))
        .andExpect(jsonPath("$.data.inHand").value("-50.00"))
        .andExpect(jsonPath("$.data.pendingDiscrepancy.kind").value("EXCESS"));
    JsonNode day = data(call(get("/api/v1/cash/reconciliation?date=" + today).with(bearer(admin))));
    JsonNode row =
        StreamSupport.stream(day.get("employees").spliterator(), false)
            .filter(e -> e.get("employeeCode").asText().equals(collector.getEmployeeCode()))
            .findFirst()
            .orElseThrow();
    assertThat(row.get("excess").asText()).isEqualTo("50.00");
    assertThat(row.get("closing").asText()).isEqualTo("-50.00");

    // Reversing the handover cancels its pending difference; nothing is left open.
    send(
            admin,
            "/api/v1/cash/movements/" + h.get("movementNo").asText() + "/reverse",
            Map.of("reason", "Entered against the wrong collector"))
        .andExpect(status().isCreated());
    JsonNode cancelled = discrepancy(id);
    assertThat(cancelled.get("status").asText()).isEqualTo("CANCELLED");
    assertThat(cancelled.get("remarks").asText())
        .isEqualTo("Handover reversed: Entered against the wrong collector");
    assertThat(cancelled.at("/handover/status").asText()).isEqualTo("REVERSED");
    call(get("/api/v1/me/cash").with(bearer(mine)))
        .andExpect(jsonPath("$.data.inHand").value("200.00"))
        .andExpect(jsonPath("$.data.pendingDiscrepancy").value(org.hamcrest.Matchers.nullValue()));
    call(post("/api/v1/cash/discrepancies/" + id + "/resolve")
            .with(bearer(admin))
            .contentType(MediaType.APPLICATION_JSON)
            .content("{\"remarks\":\"Too late now\"}"))
        .andExpect(status().isConflict());
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }
}
