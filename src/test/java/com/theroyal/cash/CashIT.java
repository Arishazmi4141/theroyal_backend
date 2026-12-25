package com.theroyal.cash;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
 * Cash & capital (spec §14, §16, A-24): capital, drawings, transfers and employee handovers post
 * one journal each, are reversed with a reason, and the positions and the daily employee
 * reconciliation follow the ledger.
 */
class CashIT extends IntegrationTest {

  @Autowired AuditLogRepository auditLogs;
  @Autowired Clock clock;

  String admin;
  LocalDate today;

  @BeforeEach
  void setUp() throws Exception {
    admin = adminToken();
    today = LocalDate.now(clock);
  }

  // ------------------------------------------------------------------ helpers

  ResultActions send(String token, String path, Object body, UUID key) throws Exception {
    return call(
        post(path)
            .with(bearer(token))
            .header("Idempotency-Key", key.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body)));
  }

  JsonNode posted(String path, Object body) throws Exception {
    return body(send(admin, path, body, UUID.randomUUID()).andExpect(status().isCreated()))
        .get("data");
  }

  static Map<String, Object> money(String amount, String account) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("amount", amount);
    body.put("account", account);
    return body;
  }

  JsonNode positions(String token) throws Exception {
    return body(call(get("/api/v1/cash/positions").with(bearer(token))).andExpect(status().isOk()))
        .get("data");
  }

  static BigDecimal amount(JsonNode node, String field) {
    return new BigDecimal(node.get(field).asText());
  }

  /** The lines of a movement's journals, as "code:debit:credit", original first. */
  List<String> journal(String movementNo) {
    return jdbc.queryForList(
        "SELECT a.code || ':' || e.debit || ':' || e.credit || (CASE WHEN j.reversal_of_journal_id"
            + " IS NULL THEN '' ELSE ':R' END) FROM ledger_entries e"
            + " JOIN ledger_accounts a ON a.id = e.account_id"
            + " JOIN ledger_journals j ON j.id = e.journal_id"
            + " JOIN cash_movements m ON m.id = j.cash_movement_id"
            + " WHERE m.movement_no = ? ORDER BY j.id, e.id",
        String.class,
        movementNo);
  }

  // ------------------------------------------------------------------ tests

  @Test
  void capitalDrawingsAndTransfersMoveTheBooks() throws Exception {
    JsonNode before = positions(admin);

    UUID key = UUID.randomUUID();
    Map<String, Object> capital = money("100000.00", "CASH");
    capital.put("referenceNo", "Owner's savings");
    JsonNode in =
        body(send(admin, "/api/v1/cash/capital-in", capital, key).andExpect(status().isCreated()))
            .get("data");
    String inNo = in.get("movementNo").asText();
    assertThat(inNo).matches("CM-" + today.getYear() + "-\\d{5}");
    assertThat(in.get("type").asText()).isEqualTo("CAPITAL_IN");
    assertThat(in.get("date").asText()).isEqualTo(today.toString());
    assertThat(in.get("fromAccount").asText()).isEqualTo("3000");
    assertThat(in.get("toAccount").asText()).isEqualTo("1000");
    assertThat(in.get("journalNo").asText()).startsWith("JV-");
    assertThat(journal(inNo)).containsExactly("1000:100000.00:0.00", "3000:0.00:100000.00");
    send(admin, "/api/v1/cash/capital-in", capital, key)
        .andExpect(status().isCreated())
        .andExpect(header().string("Idempotent-Replayed", "true"))
        .andExpect(jsonPath("$.data.movementNo").value(inNo));
    assertThat(journal(inNo)).hasSize(2);

    Map<String, Object> transfer = new LinkedHashMap<>();
    transfer.put("amount", "20000.00");
    transfer.put("from", "CASH");
    transfer.put("to", "BANK");
    String trNo = posted("/api/v1/cash/transfers", transfer).get("movementNo").asText();
    assertThat(journal(trNo)).containsExactly("1100:20000.00:0.00", "1000:0.00:20000.00");
    String drNo =
        posted("/api/v1/cash/drawings", money("5000.00", "BANK")).get("movementNo").asText();
    assertThat(journal(drNo)).containsExactly("3100:5000.00:0.00", "1100:0.00:5000.00");

    JsonNode after = positions(admin);
    assertThat(amount(after, "businessCash").subtract(amount(before, "businessCash")))
        .isEqualByComparingTo("80000.00");
    assertThat(amount(after, "bank").subtract(amount(before, "bank")))
        .isEqualByComparingTo("15000.00");
    assertThat(amount(after, "capitalIn").subtract(amount(before, "capitalIn")))
        .isEqualByComparingTo("100000.00");
    assertThat(amount(after, "drawings").subtract(amount(before, "drawings")))
        .isEqualByComparingTo("5000.00");
    assertThat(amount(after, "netCapital").subtract(amount(before, "netCapital")))
        .isEqualByComparingTo("95000.00");

    // Taking out more than the books show must be acknowledged.
    Map<String, Object> big = money("999999999.00", "BANK");
    send(admin, "/api/v1/cash/drawings", big, UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("WARNINGS_NOT_ACKNOWLEDGED"));
    big.put("acknowledgedWarnings", List.of("BALANCE_GOES_NEGATIVE"));
    posted("/api/v1/cash/drawings", big);

    // Validation.
    transfer.put("to", "CASH");
    send(admin, "/api/v1/cash/transfers", transfer, UUID.randomUUID())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("to"));
    Map<String, Object> future = money("10.00", "CASH");
    future.put("date", today.plusDays(1).toString());
    send(admin, "/api/v1/cash/capital-in", future, UUID.randomUUID())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("date"));
    Map<String, Object> older = money("10.00", "BANK");
    older.put("date", today.minusYears(2).toString());
    JsonNode opening = posted("/api/v1/cash/capital-in", older);
    assertThat(opening.get("movementNo").asText()).startsWith("CM-" + (today.getYear() - 2) + "-");
    assertThat(
            jdbc.queryForObject(
                "SELECT txn_date FROM ledger_journals WHERE journal_no = ?",
                LocalDate.class,
                opening.get("journalNo").asText()))
        .isEqualTo(today.minusYears(2));
    // D-90: an entry in another year does not restart this year's numbers.
    JsonNode next = posted("/api/v1/cash/capital-in", money("10.00", "CASH"));
    assertThat(next.get("movementNo").asText()).matches("CM-" + today.getYear() + "-\\d{5}");
    assertThat(next.get("movementNo").asText()).isGreaterThan(drNo);
    assertThat(next.get("journalNo").asText()).isGreaterThan(in.get("journalNo").asText());

    // Reversal: a new journal pointing at the original, dated today.
    UUID reverseKey = UUID.randomUUID();
    Map<String, String> reason = Map.of("reason", "Entered twice by mistake");
    JsonNode reversed =
        body(send(admin, "/api/v1/cash/movements/" + inNo + "/reverse", reason, reverseKey)
                .andExpect(status().isCreated()))
            .get("data");
    assertThat(reversed.get("status").asText()).isEqualTo("REVERSED");
    assertThat(reversed.get("reversalReason").asText()).isEqualTo("Entered twice by mistake");
    assertThat(reversed.get("reversalJournalNo").asText()).startsWith("JV-");
    assertThat(journal(inNo))
        .containsExactly(
            "1000:100000.00:0.00",
            "3000:0.00:100000.00",
            "3000:100000.00:0.00:R",
            "1000:0.00:100000.00:R");
    send(admin, "/api/v1/cash/movements/" + inNo + "/reverse", reason, reverseKey)
        .andExpect(status().isCreated())
        .andExpect(header().string("Idempotent-Replayed", "true"));
    send(admin, "/api/v1/cash/movements/" + inNo + "/reverse", reason, UUID.randomUUID())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("MOVEMENT_ALREADY_REVERSED"));
    send(admin, "/api/v1/cash/movements/CM-1999-00001/reverse", reason, UUID.randomUUID())
        .andExpect(status().isNotFound());

    call(get("/api/v1/cash/movements?type=CAPITAL_IN&status=REVERSED").with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].movementNo").value(inNo));
    call(get("/api/v1/cash/movements?type=TRANSFER&type=DRAWING&sort=amount,asc")
            .with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(3))
        .andExpect(jsonPath("$.data[0].movementNo").value(drNo));
    call(get("/api/v1/cash/movements?sort=nope").with(bearer(admin)))
        .andExpect(status().isBadRequest());
    call(get("/api/v1/cash/movements/" + trNo).with(bearer(admin)))
        .andExpect(jsonPath("$.data.fromAccountName").value("Cash — Business"));
    assertThat(
            auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("CASH_MOVEMENT", inNo).stream()
                .map(AuditLog::getAction))
        .containsExactly("CASH_MOVEMENT_POSTED", "CASH_MOVEMENT_REVERSED");
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }

  @Test
  void aCollectorHandsOverCashAndTheDayReconciles() throws Exception {
    Employee collector = createEmployee();
    Customer customer = createCustomer("Geeta Sharma");
    assign(collector, customer);
    String mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);

    Map<String, Object> loan = new LinkedHashMap<>();
    loan.put("customerId", customer.getPublicId().toString());
    loan.put("principal", "20000.00");
    loan.put("inputMode", "TOTAL");
    loan.put("totalPayable", "24000.00");
    loan.put("installmentCount", 120);
    loan.put("disbursementMethod", "CASH");
    String loanNo = posted("/api/v1/loans/daily", loan).get("loanNumber").asText();
    Map<String, Object> pay = new LinkedHashMap<>();
    pay.put("loanNumber", loanNo);
    pay.put("amount", "1000.00");
    pay.put("method", "CASH");
    send(mine, "/api/v1/collections", pay, UUID.randomUUID()).andExpect(status().isCreated());

    call(get("/api/v1/me/cash").with(bearer(mine)))
        .andExpect(jsonPath("$.data.tracked").value(true))
        .andExpect(jsonPath("$.data.inHand").value("1000.00"))
        .andExpect(jsonPath("$.data.collectedToday").value("1000.00"))
        .andExpect(jsonPath("$.data.handedOverToday").value("0.00"));
    call(get("/api/v1/me/cash").with(bearer(admin)))
        .andExpect(jsonPath("$.data.tracked").value(false))
        .andExpect(jsonPath("$.data.inHand").value("0.00"));
    call(get("/api/v1/cash/positions").with(bearer(mine))).andExpect(status().isForbidden());

    Map<String, Object> handover = new LinkedHashMap<>();
    handover.put("employeeId", collector.getPublicId().toString());
    // A difference either way must be acknowledged first (Q-15).
    handover.put("amount", "1200.00");
    send(admin, "/api/v1/cash/handovers", handover, UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("WARNINGS_NOT_ACKNOWLEDGED"))
        .andExpect(
            jsonPath("$.error.message")
                .value(org.hamcrest.Matchers.containsString("HANDOVER_EXCESS")));
    handover.put("amount", "800.00");
    send(admin, "/api/v1/cash/handovers", handover, UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(
            jsonPath("$.error.message")
                .value(org.hamcrest.Matchers.containsString("HANDOVER_SHORTAGE")));
    handover.put("differenceReason", "Kept ₹200 for fuel, to be returned");
    handover.put("acknowledgedWarnings", List.of("HANDOVER_SHORTAGE"));
    JsonNode h = posted("/api/v1/cash/handovers", handover);
    assertThat(h.at("/discrepancy/kind").asText()).isEqualTo("SHORTAGE");
    assertThat(h.at("/discrepancy/amount").asText()).isEqualTo("200.00");
    assertThat(h.at("/discrepancy/status").asText()).isEqualTo("PENDING");
    assertThat(h.get("acceptedDifference").asText()).isEqualTo("0.00");
    String hNo = h.get("movementNo").asText();
    assertThat(h.get("type").asText()).isEqualTo("HANDOVER");
    assertThat(h.get("expectedAmount").asText()).isEqualTo("1000.00");
    assertThat(h.at("/employee/employeeCode").asText()).isEqualTo(collector.getEmployeeCode());
    String inHandCode =
        jdbc.queryForObject(
            "SELECT code FROM ledger_accounts WHERE employee_id = ?",
            String.class,
            collector.getId());
    assertThat(journal(hNo)).containsExactly("1000:800.00:0.00", inHandCode + ":0.00:800.00");
    assertThat(
            jdbc.queryForObject(
                "SELECT txn_type FROM ledger_journals WHERE journal_no = ?",
                String.class,
                h.get("journalNo").asText()))
        .isEqualTo("CASH_HANDOVER");

    JsonNode me = body(call(get("/api/v1/me/cash").with(bearer(mine)))).get("data");
    assertThat(me.get("inHand").asText()).isEqualTo("200.00");
    assertThat(me.get("handedOverToday").asText()).isEqualTo("800.00");
    assertThat(me.at("/recentHandovers/0/movementNo").asText()).isEqualTo(hNo);
    assertThat(me.at("/pendingDiscrepancy/kind").asText()).isEqualTo("SHORTAGE");
    assertThat(me.at("/pendingDiscrepancy/amount").asText()).isEqualTo("200.00");
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM notifications WHERE user_id = ? AND title = ?",
                Long.class,
                collector.getUser().getId(),
                "Cash handover recorded: " + hNo))
        .isEqualTo(1);

    JsonNode person =
        java.util.stream.StreamSupport.stream(
                positions(admin).get("employees").spliterator(), false)
            .filter(e -> e.get("employeeCode").asText().equals(collector.getEmployeeCode()))
            .findFirst()
            .orElseThrow();
    assertThat(person.get("inHand").asText()).isEqualTo("200.00");
    assertThat(person.get("lastHandoverDate").asText()).isEqualTo(today.toString());

    JsonNode day =
        body(call(get("/api/v1/cash/reconciliation?date=" + today).with(bearer(admin))))
            .get("data");
    JsonNode row =
        java.util.stream.StreamSupport.stream(day.get("employees").spliterator(), false)
            .filter(e -> e.get("employeeCode").asText().equals(collector.getEmployeeCode()))
            .findFirst()
            .orElseThrow();
    assertThat(row.get("opening").asText()).isEqualTo("0.00");
    assertThat(row.get("collected").asText()).isEqualTo("1000.00");
    assertThat(row.get("reversed").asText()).isEqualTo("0.00");
    assertThat(row.get("handedOver").asText()).isEqualTo("800.00");
    assertThat(row.get("closing").asText()).isEqualTo("200.00");
    assertThat(row.get("shortage").asText()).isEqualTo("200.00");
    assertThat(row.get("excess").asText()).isEqualTo("0.00");
    assertThat(row.get("handovers").asInt()).isEqualTo(1);
    JsonNode tomorrowView =
        body(call(
                get("/api/v1/cash/reconciliation?date=" + today.minusDays(1)).with(bearer(admin))))
            .get("data");
    assertThat(tomorrowView.get("date").asText()).isEqualTo(today.minusDays(1).toString());
    call(get("/api/v1/cash/reconciliation?date=" + today.plusDays(1)).with(bearer(admin)))
        .andExpect(status().isBadRequest());

    // Nobody else holds cash; the rest is handed over in full without a reason.
    Map<String, Object> nobody = new LinkedHashMap<>();
    nobody.put("employeeId", createEmployee().getPublicId().toString());
    nobody.put("amount", "1.00");
    send(admin, "/api/v1/cash/handovers", nobody, UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("NO_CASH_IN_HAND"));
    Map<String, Object> rest = new LinkedHashMap<>();
    rest.put("employeeId", collector.getPublicId().toString());
    rest.put("amount", "200.00");
    rest.put("to", "BANK");
    rest.put("differenceReason", "ignored when nothing is left");
    JsonNode full = posted("/api/v1/cash/handovers", rest);
    assertThat(full.get("differenceReason").isNull()).isTrue();
    assertThat(full.get("discrepancy").isNull()).isTrue();
    assertThat(full.get("toAccount").asText()).isEqualTo("1100");
    // The rest arrived, so the earlier shortage is settled by this handover.
    assertThat(
            jdbc.queryForObject(
                "SELECT d.status || ':' || sm.movement_no FROM cash_discrepancies d"
                    + " JOIN cash_movements m ON m.id = d.movement_id"
                    + " JOIN cash_movements sm ON sm.id = d.superseded_by_movement_id"
                    + " WHERE m.movement_no = ?",
                String.class,
                hNo))
        .isEqualTo("SUPERSEDED:" + full.get("movementNo").asText());

    // Reversing a handover puts the cash back in the collector's hand.
    send(
            admin,
            "/api/v1/cash/movements/" + hNo + "/reverse",
            Map.of("reason", "Counted wrongly"),
            UUID.randomUUID())
        .andExpect(status().isCreated());
    call(get("/api/v1/me/cash").with(bearer(mine)))
        .andExpect(jsonPath("$.data.inHand").value("800.00"));
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }

  @Test
  void theDatabaseGuardsCashMovements() throws Exception {
    String no =
        posted("/api/v1/cash/capital-in", money("500.00", "CASH")).get("movementNo").asText();
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
    assertRefused("append-only", "UPDATE cash_movements SET amount = 1 WHERE movement_no = ?", no);
    assertRefused("append-only", "DELETE FROM cash_movements WHERE movement_no = ?", no);
    assertRefused(
        "do not fit",
        "INSERT INTO cash_movements (movement_no, type, amount, movement_date, from_account_id,"
            + " to_account_id, created_by) SELECT 'CM-T-1', 'DRAWING', 5, current_date,"
            + " (SELECT id FROM ledger_accounts WHERE code = '3000'),"
            + " (SELECT id FROM ledger_accounts WHERE code = '1000'), created_by"
            + " FROM cash_movements WHERE movement_no = ?",
        no);
    // A movement without its journal is refused (checked immediately from here on).
    assertThatThrownBy(() ->
            jdbc.update(
                "INSERT INTO cash_movements (movement_no, type, amount, movement_date,"
                    + " from_account_id, to_account_id, created_by)"
                    + " SELECT 'CM-T-2', 'CAPITAL_IN', 5, current_date,"
                    + " (SELECT id FROM ledger_accounts WHERE code = '3000'),"
                    + " (SELECT id FROM ledger_accounts WHERE code = '1000'), created_by"
                    + " FROM cash_movements WHERE movement_no = ?",
                no))
        .rootCause()
        .hasMessageContaining("has no journal");
  }
}
