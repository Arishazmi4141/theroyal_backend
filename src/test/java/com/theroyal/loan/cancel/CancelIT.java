package com.theroyal.loan.cancel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.audit.repository.AuditLogRepository;
import com.theroyal.customer.entity.Customer;
import com.theroyal.employee.entity.Employee;
import com.theroyal.scheduler.service.ReconciliationChecks;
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
 * Cancelling a loan entered by mistake (OD-7) through the API: the reversal journal, the loan owing
 * nothing, the reports and dashboard netting it out, what blocks a cancellation, who may do it and
 * the database guards (V14).
 */
class CancelIT extends IntegrationTest {

  @Autowired AuditLogRepository auditLogs;
  @Autowired ReconciliationChecks reconciliation;
  @Autowired Clock clock;

  String admin;
  String mine;
  LocalDate today;
  Employee collector;

  @BeforeEach
  void setUp() throws Exception {
    admin = adminToken();
    today = LocalDate.now(clock);
    collector = createEmployee();
    mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);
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
    return body(call(post("/api/v1/loans/" + type)
                .with(bearer(admin))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(toJson(body)))
            .andExpect(status().isCreated()))
        .at("/data/loanNumber")
        .asText();
  }

  String pay(String loanNo, String amount) throws Exception {
    return body(call(post("/api/v1/collections")
                .with(bearer(admin))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(toJson(Map.of("loanNumber", loanNo, "amount", amount, "method", "CASH"))))
            .andExpect(status().isCreated()))
        .at("/data/receipt/receiptNumber")
        .asText();
  }

  ResultActions preview(String token, String loanNo) throws Exception {
    return call(get("/api/v1/loans/" + loanNo + "/cancel-preview").with(bearer(token)));
  }

  ResultActions cancel(String token, String loanNo, Object body, UUID key) throws Exception {
    var request =
        post("/api/v1/loans/" + loanNo + "/cancel")
            .with(bearer(token))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body));
    if (key != null) {
      request.header("Idempotency-Key", key.toString());
    }
    return call(request);
  }

  JsonNode report(String type, String query) throws Exception {
    return body(call(get("/api/v1/reports/" + type + query).with(bearer(admin)))
            .andExpect(status().isOk()))
        .get("data");
  }

  JsonNode summary(String query) throws Exception {
    return body(call(get("/api/v1/dashboard/admin/summary" + query).with(bearer(admin)))
            .andExpect(status().isOk()))
        .get("data");
  }

  static BigDecimal money(JsonNode node, String pointer) {
    String text = node.at(pointer).asText();
    return new BigDecimal(text.isEmpty() || text.equals("null") ? "0" : text);
  }

  /** The lines of the loan's journals of one type, as "code:debit:credit". */
  List<String> lines(String loanNo, String type) {
    return jdbc.queryForList(
        "SELECT a.code || ':' || e.debit || ':' || e.credit FROM ledger_entries e"
            + " JOIN ledger_journals j ON j.id = e.journal_id"
            + " JOIN ledger_accounts a ON a.id = e.account_id"
            + " JOIN loan_accounts l ON l.id = j.loan_id"
            + " WHERE l.loan_number = ? AND j.txn_type = ? ORDER BY e.id",
        String.class,
        loanNo,
        type);
  }

  // ------------------------------------------------------------------ cancelling

  @Test
  void anUntouchedLoanIsCancelledByReversingItsDisbursement() throws Exception {
    String period = "?from=" + today.minusDays(3) + "&to=" + today;
    JsonNode disbBefore = report("disbursements", period);
    JsonNode dashBefore = summary(period).get("period");

    Map<String, Object> body = daily(customer("Asha Devi"));
    body.put("disbursementDate", today.minusDays(3).toString());
    body.put("acknowledgedWarnings", List.of("BACKDATED_DISBURSEMENT"));
    String no = create("daily", body);

    // An open top-up request is no money yet: it does not block and is cancelled with the loan.
    call(postJson(
                "/api/v1/loans/" + no + "/topups",
                toJson(Map.of("amount", "5000.00", "reason", "Stock for the festival season")))
            .bearer(admin))
        .andExpect(status().isCreated());

    JsonNode p = body(preview(admin, no).andExpect(status().isOk())).get("data");
    assertThat(p.get("cancellable").asBoolean()).isTrue();
    assertThat(p.get("blockers")).isEmpty();
    assertThat(p.get("principal").asText()).isEqualTo("20000.00");
    assertThat(p.get("disbursementDate").asText()).isEqualTo(today.minusDays(3).toString());
    assertThat(p.get("reversalDate").asText()).isEqualTo(today.toString());
    assertThat(p.get("openTopupRequests").asInt()).isEqualTo(1);
    assertThat(p.at("/reversalLines/0/accountCode").asText()).isEqualTo("1200");
    assertThat(p.at("/reversalLines/0/credit").asText()).isEqualTo("20000.00");
    assertThat(p.at("/reversalLines/1/accountCode").asText()).isEqualTo("1000");
    assertThat(p.at("/reversalLines/1/debit").asText()).isEqualTo("20000.00");

    // Validation: key, reason.
    cancel(admin, no, Map.of("reason", "Entered twice by mistake"), null)
        .andExpect(status().isBadRequest());
    cancel(admin, no, Map.of(), UUID.randomUUID())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("reason"));
    cancel(admin, no, Map.of("reason", "oops"), UUID.randomUUID())
        .andExpect(status().isBadRequest());

    UUID key = UUID.randomUUID();
    JsonNode done =
        body(cancel(admin, no, Map.of("reason", "Entered twice by mistake"), key)
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replayed", "false")))
            .get("data");
    assertThat(done.get("amount").asText()).isEqualTo("20000.00");
    assertThat(done.at("/loan/status").asText()).isEqualTo("CANCELLED");
    assertThat(done.at("/loan/cancelReason").asText()).isEqualTo("Entered twice by mistake");
    assertThat(done.at("/loan/cancelledAt").isNull()).isFalse();
    assertThat(done.at("/loan/balances/totalOutstanding").asText()).isEqualTo("0.00");
    assertThat(done.at("/loan/balances/arrears").asText()).isEqualTo("0.00");
    assertThat(done.at("/loan/principalOutstanding").asText()).isEqualTo("0.00");
    String journalNo = done.get("journalNo").asText();

    // Same key: replayed, nothing posted twice. A new key: refused, the loan has ended.
    cancel(admin, no, Map.of("reason", "Entered twice by mistake"), key)
        .andExpect(status().isOk())
        .andExpect(header().string("Idempotent-Replayed", "true"))
        .andExpect(jsonPath("$.data.journalNo").value(journalNo));
    cancel(admin, no, Map.of("reason", "Entered twice by mistake"), UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("LOAN_NOT_ACTIVE"));
    JsonNode after = body(preview(admin, no).andExpect(status().isOk())).get("data");
    assertThat(after.get("cancellable").asBoolean()).isFalse();
    assertThat(after.at("/blockers/0/code").asText()).isEqualTo("LOAN_NOT_ACTIVE");

    // The ledger: the reversal swaps the disbursement's lines, so the loan's 1200 is back to 0.
    assertThat(lines(no, "DISBURSEMENT"))
        .containsExactly("1200:20000.00:0.00", "1000:0.00:20000.00");
    assertThat(lines(no, "DISBURSEMENT_REVERSAL"))
        .containsExactly("1200:0.00:20000.00", "1000:20000.00:0.00");
    assertThat(
            jdbc.queryForObject(
                "SELECT r.txn_date || ':' || (r.reversal_of_journal_id = d.id)"
                    + " FROM ledger_journals r JOIN ledger_journals d ON d.loan_id = r.loan_id"
                    + " AND d.txn_type = 'DISBURSEMENT' WHERE r.journal_no = ?",
                String.class,
                journalNo))
        .isEqualTo(today + ":true");
    assertThat(
            jdbc.queryForObject(
                "SELECT status || ':' || total_outstanding || ':' || cancel_reason"
                    + " FROM loan_accounts WHERE loan_number = ?",
                String.class,
                no))
        .isEqualTo("CANCELLED:0.00:Entered twice by mistake");
    assertThat(
            jdbc.queryForObject(
                "SELECT string_agg(t.status, ',') FROM loan_topups t"
                    + " JOIN loan_accounts l ON l.id = t.loan_id WHERE l.loan_number = ?",
                String.class,
                no))
        .isEqualTo("CANCELLED");
    assertThat(auditLogs.findAll())
        .anyMatch(a -> a.getAction().equals("LOAN_CANCELLED") && no.equals(a.getEntityId()));
    assertThat(reconciliation.run().mismatches()).noneMatch(m -> no.equals(m.reference()));

    // Reports and dashboard: the loan stays on its disbursement day, the reversal takes it back
    // today, so the period nets to zero and the report agrees with the ledger.
    JsonNode disb = report("disbursements", period);
    assertThat(disb.get("rows").findValuesAsText("loan").stream().filter(no::equals).count())
        .isEqualTo(2);
    JsonNode cancelledRow = null;
    for (JsonNode r : disb.get("rows")) {
      if (r.at("/cells/loan").asText().equals(no)
          && r.at("/cells/date").asText().equals(today.toString())) {
        cancelledRow = r.get("cells");
      }
    }
    assertThat(cancelledRow).isNotNull();
    assertThat(cancelledRow.get("kind").asText()).isEqualTo("Cancelled (reversal)");
    assertThat(cancelledRow.get("netCash").asText()).isEqualTo("-20000.00");
    assertThat(
            money(disb, "/totals/cells/netCash")
                .subtract(money(disbBefore, "/totals/cells/netCash")))
        .isEqualByComparingTo("0");
    JsonNode dash = summary(period).get("period");
    assertThat(money(dash, "/moneyDisbursed").subtract(money(dashBefore, "/moneyDisbursed")))
        .isEqualByComparingTo("0");
    assertThat(money(dash, "/grossNewLending").subtract(money(dashBefore, "/grossNewLending")))
        .isEqualByComparingTo("0");
    assertThat(money(disb, "/totals/cells/netCash"))
        .isEqualByComparingTo(money(dash, "/moneyDisbursed"));
    JsonNode todayOnly = summary("?from=" + today + "&to=" + today).get("period");
    JsonNode disbToday = report("disbursements", "?from=" + today + "&to=" + today);
    assertThat(money(disbToday, "/totals/cells/netCash"))
        .isEqualByComparingTo(money(todayOnly, "/moneyDisbursed"));

    // A cancelled loan takes no collection.
    call(post("/api/v1/collections")
            .with(bearer(admin))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(Map.of("loanNumber", no, "amount", "200.00", "method", "CASH"))))
        .andExpect(status().isUnprocessableEntity());

    // The database guards (V14).
    String other = create("daily", daily(customer("Mohan Lal")));
    String paid = create("daily", daily(customer("Rekha Rani")));
    pay(paid, "200.00");

    // A reversal on a loan that is not cancelled (checked at commit).
    jdbc.execute("SAVEPOINT reversal");
    jdbc.update(
        "INSERT INTO ledger_journals (journal_no, txn_type, txn_date, loan_id,"
            + " reversal_of_journal_id, narration)"
            + " SELECT 'JV-TEST-0001', 'DISBURSEMENT_REVERSAL', current_date, l.id, d.id, 'test'"
            + " FROM loan_accounts l JOIN ledger_journals d ON d.loan_id = l.id"
            + " AND d.txn_type = 'DISBURSEMENT' WHERE l.loan_number = ?",
        other);
    jdbc.update(
        "INSERT INTO ledger_entries (journal_id, account_id, loan_id, debit, credit)"
            + " SELECT j.id, a.id, CASE WHEN a.code = '1200' THEN j.loan_id END,"
            + " CASE WHEN a.code = '1000' THEN 20000 ELSE 0 END,"
            + " CASE WHEN a.code = '1200' THEN 20000 ELSE 0 END"
            + " FROM ledger_journals j CROSS JOIN ledger_accounts a"
            + " WHERE j.journal_no = 'JV-TEST-0001' AND a.code IN ('1000', '1200')");
    assertRefused("has a disbursement reversal but is ACTIVE", "SET CONSTRAINTS ALL IMMEDIATE");
    jdbc.execute("ROLLBACK TO SAVEPOINT reversal");

    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
    assertRefused(
        "cannot change from CANCELLED to ACTIVE",
        "UPDATE loan_accounts SET status = 'ACTIVE' WHERE loan_number = ?",
        no);
    assertRefused(
        "ck_loan_cancelled_fields",
        "UPDATE loan_accounts SET status = 'CANCELLED', total_outstanding = 0 WHERE loan_number = ?",
        other);
    assertRefused(
        "ck_loan_cancelled_untouched",
        "UPDATE loan_accounts SET status = 'CANCELLED', total_outstanding = 0, cancel_reason = 'x',"
            + " cancelled_at = now(), cancelled_by = created_by WHERE loan_number = ?",
        paid);
    assertRefused(
        "must have exactly its disbursement and one reversal",
        "UPDATE loan_accounts SET status = 'CANCELLED', total_outstanding = 0, cancel_reason = 'x',"
            + " cancelled_at = now(), cancelled_by = created_by WHERE loan_number = ?",
        other);
  }

  @Test
  void aLoanWithAnythingOnItCannotBeCancelled() throws Exception {
    // A receipt blocks, even after it was reversed.
    String paid = create("daily", daily(customer("Om Prakash")));
    String receipt = pay(paid, "200.00");
    JsonNode p = body(preview(admin, paid).andExpect(status().isOk())).get("data");
    assertThat(p.get("cancellable").asBoolean()).isFalse();
    assertThat(p.at("/blockers/0/code").asText()).isEqualTo("HAS_RECEIPTS");
    assertThat(p.get("summary").asText()).contains("1 receipt was recorded");
    cancel(admin, paid, Map.of("reason", "Entered by mistake"), UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("LOAN_HAS_ACTIVITY"));
    call(post("/api/v1/collections/" + receipt + "/reverse")
            .with(bearer(admin))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(Map.of("reason", "Wrong loan"))))
        .andExpect(status().isCreated());
    preview(admin, paid)
        .andExpect(jsonPath("$.data.cancellable").value(false))
        .andExpect(jsonPath("$.data.blockers[0].code").value("HAS_RECEIPTS"));

    // A schedule change blocks.
    String moved = create("daily", daily(customer("Kavita Joshi")));
    call(post("/api/v1/loans/" + moved + "/reschedule")
            .with(bearer(admin))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(
                toJson(Map.of("installmentAmount", "100.00", "reason", "Smaller amount agreed"))))
        .andExpect(status().isOk());
    preview(admin, moved)
        .andExpect(jsonPath("$.data.cancellable").value(false))
        .andExpect(jsonPath("$.data.blockers[0].code").value("SCHEDULE_CHANGED"));

    // A monthly loan paid out by UPI is cancelled back to the bank account.
    Map<String, Object> monthly = new LinkedHashMap<>();
    monthly.put("customerId", customer("Arun Singh").getPublicId().toString());
    monthly.put("principal", "10000.00");
    monthly.put("pricingModel", "FIXED_TOTAL");
    monthly.put("totalPayable", "12000.00");
    monthly.put("disbursementMethod", "UPI");
    String m = create("monthly", monthly);
    cancel(admin, m, Map.of("reason", "Customer changed their mind"), UUID.randomUUID())
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.loan.status").value("CANCELLED"));
    assertThat(lines(m, "DISBURSEMENT_REVERSAL"))
        .containsExactly("1200:0.00:10000.00", "1100:10000.00:0.00");

    // Collectors may not cancel, even their own customers' daily loans; unknown loans are 404.
    String d = create("daily", daily(customer("Rekha Rani")));
    preview(mine, d).andExpect(status().isForbidden());
    cancel(mine, d, Map.of("reason", "Trying from the field"), UUID.randomUUID())
        .andExpect(status().isForbidden());
    preview(admin, "DL-1999-99999").andExpect(status().isNotFound());
    preview(admin, d).andExpect(jsonPath("$.data.cancellable").value(true));
  }
}
