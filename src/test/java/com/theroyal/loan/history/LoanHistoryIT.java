package com.theroyal.loan.history;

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
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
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
 * A loan's history (A-10 History tab): one timeline built from the loan's own records, renewal
 * links both ways, schedule versions, the receipts summary and who may read it.
 */
class LoanHistoryIT extends IntegrationTest {

  @Autowired Clock clock;

  String admin;
  String mine;
  Employee collector;
  LocalDate today;

  @BeforeEach
  void setUp() throws Exception {
    admin = adminToken();
    collector = createEmployee();
    mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);
    today = LocalDate.now(clock);
  }

  // ------------------------------------------------------------------ helpers

  Customer customer(String name) {
    Customer c = createCustomer(name);
    assign(collector, c);
    return c;
  }

  Map<String, Object> daily(Customer c) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("customerId", c.getPublicId().toString());
    body.put("principal", "20000.00");
    body.put("inputMode", "TOTAL");
    body.put("totalPayable", "24000.00");
    body.put("installmentCount", 120);
    body.put("disbursementMethod", "CASH");
    return body;
  }

  String create(String type, Map<String, Object> body) throws Exception {
    return body(action(admin, "/api/v1/loans/" + type, body).andExpect(status().isCreated()))
        .at("/data/loanNumber")
        .asText();
  }

  ResultActions action(String token, String path, Object body) throws Exception {
    return call(
        post(path)
            .with(bearer(token))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body)));
  }

  String pay(String token, String loanNo, String amount) throws Exception {
    return body(action(
                token,
                "/api/v1/collections",
                Map.of("loanNumber", loanNo, "amount", amount, "method", "CASH"))
            .andExpect(status().isCreated()))
        .at("/data/receipt/receiptNumber")
        .asText();
  }

  ResultActions history(String token, String loanNo) throws Exception {
    return call(get("/api/v1/loans/" + loanNo + "/history").with(bearer(token)));
  }

  JsonNode history(String loanNo) throws Exception {
    return body(history(admin, loanNo).andExpect(status().isOk())).get("data");
  }

  static JsonNode event(JsonNode h, String type) {
    for (JsonNode e : h.get("events")) {
      if (e.get("type").asText().equals(type)) {
        return e;
      }
    }
    throw new AssertionError("no " + type + " event in " + h.get("events"));
  }

  static List<String> types(JsonNode h) {
    List<String> out = new ArrayList<>();
    h.get("events").forEach(e -> out.add(e.get("type").asText()));
    return out;
  }

  static void assertChronological(JsonNode h) {
    Instant previous = Instant.MIN;
    for (JsonNode e : h.get("events")) {
      Instant at = Instant.parse(e.get("at").asText());
      assertThat(at).isAfterOrEqualTo(previous);
      previous = at;
    }
  }

  // ------------------------------------------------------------------ tests

  @Test
  void everythingThatHappenedToALoanIsOneTimeline() throws Exception {
    String no = create("daily", daily(customer("Asha Devi")));

    // A top-up request, rejected.
    String topup =
        body(call(postJson(
                        "/api/v1/loans/" + no + "/topups",
                        toJson(Map.of("amount", "5000.00", "reason", "Stock for the season")))
                    .bearer(admin))
                .andExpect(status().isCreated()))
            .at("/data/id")
            .asText();
    call(postJson("/api/v1/topups/" + topup + "/reject", toJson(Map.of("note", "Repay first")))
            .bearer(admin))
        .andExpect(status().isOk());

    // A collector's receipt; their reversal request, rejected.
    String r1 = pay(mine, no, "200.00");
    String request =
        body(call(postJson(
                        "/api/v1/collections/" + r1 + "/reversal-requests",
                        toJson(Map.of("reason", "Typed the wrong amount")))
                    .bearer(mine))
                .andExpect(status().isCreated()))
            .at("/data/id")
            .asText();
    call(postJson(
                "/api/v1/reversal-requests/" + request + "/reject",
                toJson(Map.of("note", "The ledger book shows 200")))
            .bearer(admin))
        .andExpect(status().isOk());

    // An admin receipt, reversed.
    String r2 = pay(admin, no, "300.00");
    action(admin, "/api/v1/collections/" + r2 + "/reverse", Map.of("reason", "Wrong loan"))
        .andExpect(status().isCreated());

    // A reschedule, a waiver, a write-off, a recovery and its reversal.
    action(
            admin,
            "/api/v1/loans/" + no + "/reschedule",
            Map.of(
                "installmentAmount",
                "100.00",
                "reason",
                "Smaller amount agreed",
                "acknowledgedWarnings",
                List.of("PAID_INSTALLMENTS_REPLACED")))
        .andExpect(status().isOk());
    action(
            admin,
            "/api/v1/loans/" + no + "/waivers",
            Map.of("amount", "500.00", "reason", "Goodwill after illness"))
        .andExpect(status().is2xxSuccessful());
    action(
            admin,
            "/api/v1/loans/" + no + "/write-off",
            Map.of("reason", "Customer moved away, unreachable"))
        .andExpect(status().isOk());
    String rec =
        body(action(
                    admin,
                    "/api/v1/loans/" + no + "/recoveries",
                    Map.of("amount", "1000.00", "method", "CASH"))
                .andExpect(status().isCreated()))
            .at("/data/receiptNumber")
            .asText();
    action(admin, "/api/v1/recoveries/" + rec + "/reverse", Map.of("reason", "Entered twice"))
        .andExpect(status().is2xxSuccessful());

    JsonNode h = history(no);
    assertThat(h.get("loanNumber").asText()).isEqualTo(no);
    assertThat(h.get("loanType").asText()).isEqualTo("DAILY");
    assertThat(h.get("status").asText()).isEqualTo("WRITTEN_OFF");
    assertThat(h.at("/customer/name").asText()).isEqualTo("Asha Devi");
    assertThat(h.get("renewedFrom").isNull()).isTrue();
    assertThat(h.get("renewedInto").isNull()).isTrue();
    assertThat(types(h))
        .containsExactlyInAnyOrder(
            "DISBURSED",
            "TOPUP_REQUESTED",
            "TOPUP_REJECTED",
            "REVERSAL_REQUESTED",
            "REVERSAL_REJECTED",
            "RECEIPT_REVERSED",
            "RESCHEDULED",
            "INTEREST_WAIVED",
            "INTEREST_WAIVED",
            "WRITTEN_OFF",
            "RECOVERY",
            "RECOVERY_REVERSED");
    // Sorted by time. (Inside one rolled-back test transaction, columns the database stamps with
    // now() all carry the transaction start, so the order between events here says little.)
    assertChronological(h);

    JsonNode disbursed = event(h, "DISBURSED");
    assertThat(disbursed.get("amount").asText()).isEqualTo("20000.00");
    assertThat(disbursed.get("reference").asText()).startsWith("JV-");
    assertThat(disbursed.get("date").asText()).isEqualTo(today.toString());
    assertThat(disbursed.get("detail").asText())
        .isEqualTo(
            "Principal ₹20,000.00 by CASH; payable ₹24,000.00 in 120 installments of ₹200.00");
    assertThat(disbursed.get("actor").asText()).isNotBlank();
    assertThat(event(h, "TOPUP_REJECTED").get("detail").asText()).isEqualTo("Repay first");
    assertThat(event(h, "TOPUP_REQUESTED").get("link").asText())
        .isEqualTo("/admin/topups/" + topup);
    assertThat(event(h, "REVERSAL_REQUESTED").get("reference").asText()).isEqualTo(r1);
    assertThat(event(h, "REVERSAL_REQUESTED").get("actor").asText())
        .isEqualTo(users.findById(collector.getUser().getId()).orElseThrow().getFullName());
    JsonNode reversed = event(h, "RECEIPT_REVERSED");
    assertThat(reversed.get("reference").asText()).isEqualTo(r2);
    assertThat(reversed.get("amount").asText()).isEqualTo("300.00");
    assertThat(reversed.get("link").asText()).isEqualTo("/admin/collections/" + r2);
    assertThat(reversed.get("detail").asText()).endsWith("Wrong loan");
    assertThat(event(h, "RESCHEDULED").get("reference").asText()).isEqualTo("v2");
    assertThat(event(h, "RESCHEDULED").get("detail").asText()).contains("Smaller amount agreed");
    JsonNode writtenOff = event(h, "WRITTEN_OFF");
    assertThat(writtenOff.get("amount").asText()).isEqualTo("19800.00");
    assertThat(writtenOff.get("reference").asText()).startsWith("JV-");
    assertThat(writtenOff.get("detail").asText()).contains("Customer moved away");
    assertThat(event(h, "RECOVERY").get("reference").asText()).isEqualTo(rec);
    assertThat(event(h, "RECOVERY_REVERSED").get("detail").asText()).isEqualTo("Entered twice");

    assertThat(h.at("/receipts/posted").asInt()).isEqualTo(1);
    assertThat(h.at("/receipts/reversed").asInt()).isEqualTo(1);
    assertThat(h.at("/receipts/collected").asText()).isEqualTo("200.00");
    assertThat(h.at("/receipts/lastPaymentDate").asText()).isEqualTo(today.toString());
    assertThat(h.get("scheduleVersions")).hasSize(2);
    assertThat(h.at("/scheduleVersions/0/reason").asText()).isEqualTo("ORIGINAL");
    assertThat(h.at("/scheduleVersions/1/reason").asText()).isEqualTo("RESCHEDULE");
    assertThat(h.at("/scheduleVersions/1/installmentAmount").asText()).isEqualTo("100.00");
  }

  @Test
  void renewalsLinkBothLoansAndACancelledLoanShowsItsReversal() throws Exception {
    Customer c = customer("Mohan Lal");
    String old = create("daily", daily(c));
    pay(admin, old, "18000.00");
    Map<String, Object> renewal = new LinkedHashMap<>();
    renewal.put("mode", "CARRY_FORWARD");
    renewal.put("reason", "Good repayment record, wants a bigger loan");
    renewal.put("daily", daily(c));
    String newNo =
        body(action(admin, "/api/v1/loans/" + old + "/renewal", renewal)
                .andExpect(status().isCreated()))
            .at("/data/newLoan/loanNumber")
            .asText();

    JsonNode oldH = history(old);
    assertThat(oldH.get("status").asText()).isEqualTo("RENEWED");
    assertThat(oldH.at("/renewedInto/loanNumber").asText()).isEqualTo(newNo);
    assertThat(oldH.at("/renewedInto/mode").asText()).isEqualTo("CARRY_FORWARD");
    assertThat(oldH.at("/renewedInto/link").asText()).isEqualTo("/admin/loans/daily/" + newNo);
    JsonNode into = event(oldH, "RENEWED_INTO");
    assertThat(into.get("amount").asText()).isEqualTo("6000.00");
    assertThat(into.get("reference").asText()).isEqualTo(newNo);
    assertThat(into.get("detail").asText())
        .startsWith("Carry-forward: old dues ₹6,000.00 (carried ₹6,000.00, waived ₹0.00)");
    // The renewal settlement is a receipt of the old loan.
    assertThat(oldH.at("/receipts/posted").asInt()).isEqualTo(2);
    assertThat(oldH.at("/receipts/collected").asText()).isEqualTo("24000.00");

    JsonNode newH = history(newNo);
    assertThat(newH.at("/renewedFrom/loanNumber").asText()).isEqualTo(old);
    assertThat(event(newH, "RENEWED_FROM").get("amount").asText()).isEqualTo("6000.00");
    String settlement =
        jdbc.queryForObject(
            "SELECT j.journal_no FROM ledger_journals j JOIN loan_renewals r"
                + " ON r.id = j.renewal_id JOIN loan_accounts l ON l.id = r.new_loan_id"
                + " WHERE l.loan_number = ?",
            String.class,
            newNo);
    assertThat(event(newH, "DISBURSED").get("reference").asText()).isEqualTo(settlement);
    assertThat(newH.get("renewedInto").isNull()).isTrue();
    call(get("/api/v1/renewals?customerId=" + c.getPublicId()).with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].oldLoanNumber").value(old));

    // A cancelled loan: its disbursement and the reversal that undid it.
    String cancelled = create("daily", daily(customer("Rekha Rani")));
    action(admin, "/api/v1/loans/" + cancelled + "/cancel", Map.of("reason", "Entered twice"))
        .andExpect(status().isOk());
    JsonNode ch = history(cancelled);
    assertThat(types(ch)).containsExactly("DISBURSED", "CANCELLED");
    JsonNode cancel = event(ch, "CANCELLED");
    assertThat(cancel.get("amount").asText()).isEqualTo("20000.00");
    assertThat(cancel.get("detail").asText()).isEqualTo("Disbursement reversed. Entered twice");
    assertThat(cancel.get("reference").asText())
        .isEqualTo(
            jdbc.queryForObject(
                "SELECT j.journal_no FROM ledger_journals j JOIN loan_accounts l"
                    + " ON l.id = j.loan_id WHERE l.loan_number = ?"
                    + " AND j.txn_type = 'DISBURSEMENT_REVERSAL'",
                String.class,
                cancelled));

    // A monthly loan (admin only); collectors may not read histories, even of their customers.
    Map<String, Object> monthly = new LinkedHashMap<>();
    monthly.put("customerId", customer("Arun Singh").getPublicId().toString());
    monthly.put("principal", "10000.00");
    monthly.put("pricingModel", "FIXED_TOTAL");
    monthly.put("totalPayable", "12000.00");
    monthly.put("disbursementMethod", "UPI");
    String m = create("monthly", monthly);
    assertThat(types(history(m))).containsExactly("DISBURSED");
    assertThat(event(history(m), "DISBURSED").get("detail").asText()).contains("by UPI");
    history(mine, newNo).andExpect(status().isForbidden());
    history(admin, "DL-1999-99999").andExpect(status().isNotFound());
  }
}
