package com.theroyal.recovery;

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
import com.theroyal.report.ReportFixtures;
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
 * Recovery after write-off (spec §12): income to 4200 without reopening the loan, receipts from the
 * collection series, reversal, reconciliation, database guards and who may do what.
 */
class RecoveryIT extends IntegrationTest {

  @Autowired AuditLogRepository auditLogs;
  @Autowired ReconciliationChecks reconciliation;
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
    customer = createCustomer("Mohan Lal");
    assign(collector, customer);
    mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);
  }

  // ------------------------------------------------------------------ helpers

  String createLoan() throws Exception {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("customerId", customer.getPublicId().toString());
    body.put("principal", "20000.00");
    body.put("inputMode", "TOTAL");
    body.put("totalPayable", "24000.00");
    body.put("installmentCount", 120);
    body.put("disbursementMethod", "CASH");
    return body(call(post("/api/v1/loans/daily")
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

  void writeOff(String loanNo) throws Exception {
    call(post("/api/v1/loans/" + loanNo + "/write-off")
            .with(bearer(admin))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(Map.of("reason", "Customer moved away, unreachable"))))
        .andExpect(status().isOk());
  }

  Map<String, Object> recovery(String amount, String method) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("amount", amount);
    body.put("method", method);
    if (!"CASH".equals(method)) {
      body.put("referenceNo", "UTR" + unique(8));
    }
    body.put("notes", "Paid by the customer's brother");
    return body;
  }

  ResultActions recover(String token, String loanNo, Map<String, Object> body, UUID key)
      throws Exception {
    var request =
        post("/api/v1/loans/" + loanNo + "/recoveries")
            .with(bearer(token))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body));
    if (key != null) {
      request.header("Idempotency-Key", key.toString());
    }
    return call(request);
  }

  ResultActions reverse(String token, String receipt, UUID key) throws Exception {
    return call(
        post("/api/v1/recoveries/" + receipt + "/reverse")
            .with(bearer(token))
            .header("Idempotency-Key", key.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(Map.of("reason", "Entered twice by mistake"))));
  }

  /** Journal lines of a recovery, as "code:loanNo:debit:credit" ("-" for no loan). */
  List<String> journal(String receipt, boolean reversal) {
    return jdbc.queryForList(
        "SELECT a.code || ':' || coalesce(l.loan_number, '-') || ':' || e.debit || ':' || e.credit"
            + " FROM ledger_entries e JOIN ledger_accounts a ON a.id = e.account_id"
            + " JOIN ledger_journals j ON j.id = e.journal_id"
            + " JOIN loan_recoveries r ON r.id = j.recovery_id"
            + " LEFT JOIN loan_accounts l ON l.id = e.loan_id"
            + " WHERE r.receipt_number = ? AND (j.reversal_of_journal_id IS NOT NULL) = ?"
            + " ORDER BY e.id",
        String.class,
        receipt,
        reversal);
  }

  BigDecimal balance(String loanNo, String code) {
    return jdbc.queryForObject(
        "SELECT coalesce(sum(e.credit - e.debit), 0) FROM ledger_entries e"
            + " JOIN ledger_accounts a ON a.id = e.account_id"
            + " JOIN loan_accounts l ON l.id = e.loan_id"
            + " WHERE l.loan_number = ? AND a.code = ?",
        BigDecimal.class,
        loanNo,
        code);
  }

  void expectFieldError(ResultActions result, String field) throws Exception {
    JsonNode details = body(result.andExpect(status().isBadRequest())).get("error").get("details");
    assertThat(details).extracting(d -> d.get("field").asText()).contains(field);
  }

  // ------------------------------------------------------------------ tests

  @Test
  void recoveriesAreIncomeAndNeverReopenTheLoan() throws Exception {
    String no = createLoan();
    String collection = pay(no, "16000.00");
    recover(admin, no, recovery("100.00", "CASH"), UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("LOAN_NOT_WRITTEN_OFF"));
    writeOff(no); // principal 4,000 written off, interest 4,000 waived

    UUID key = UUID.randomUUID();
    Map<String, Object> cash = recovery("1500.00", "CASH");
    JsonNode r =
        body(recover(admin, no, cash, key)
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "false")))
            .get("data");
    String first = r.get("receiptNumber").asText();
    assertThat(first).startsWith("RC-");
    assertThat(r.get("status").asText()).isEqualTo("POSTED");
    assertThat(r.get("recoveryDate").asText()).isEqualTo(today.toString());
    assertThat(r.get("amount").asText()).isEqualTo("1500.00");
    assertThat(r.get("paidInto").asText()).isEqualTo("CASH");
    assertThat(r.get("loanNumber").asText()).isEqualTo(no);
    assertThat(r.get("customerName").asText()).isEqualTo("Mohan Lal");
    assertThat(r.get("journalNo").asText()).startsWith("JV-");
    assertThat(journal(first, false))
        .containsExactly("1000:-:1500.00:0.00", "4200:" + no + ":0.00:1500.00");
    recover(admin, no, cash, key)
        .andExpect(status().isCreated())
        .andExpect(header().string("Idempotent-Replayed", "true"));

    // The loan is untouched: still written off, nothing owed, no collection allowed.
    JsonNode loan = body(call(get("/api/v1/loans/" + no).with(bearer(admin)))).get("data");
    assertThat(loan.get("status").asText()).isEqualTo("WRITTEN_OFF");
    assertThat(loan.at("/balances/totalOutstanding").asText()).isEqualTo("0.00");
    assertThat(loan.at("/balances/totalCollected").asText()).isEqualTo("16000.00");

    // Validation.
    Map<String, Object> upi = recovery("100.00", "UPI");
    upi.remove("referenceNo");
    expectFieldError(recover(admin, no, upi, UUID.randomUUID()), "referenceNo");
    Map<String, Object> future = recovery("100.00", "CASH");
    future.put("recoveryDate", today.plusDays(1).toString());
    expectFieldError(recover(admin, no, future, UUID.randomUUID()), "recoveryDate");
    Map<String, Object> beforeWriteOff = recovery("100.00", "CASH");
    beforeWriteOff.put("recoveryDate", today.minusDays(1).toString());
    beforeWriteOff.put("backdateReason", "Brought in yesterday");
    expectFieldError(recover(admin, no, beforeWriteOff, UUID.randomUUID()), "recoveryDate");
    Map<String, Object> pointlessReason = recovery("100.00", "CASH");
    pointlessReason.put("backdateReason", "Not back-dated");
    expectFieldError(recover(admin, no, pointlessReason, UUID.randomUUID()), "backdateReason");
    Map<String, Object> renewal = recovery("100.00", "CASH");
    renewal.put("method", "RENEWAL");
    expectFieldError(recover(admin, no, renewal, UUID.randomUUID()), "method");

    // More than was forgiven (8,000) needs an acknowledged warning; UPI goes to the bank.
    Map<String, Object> big = recovery("7000.00", "UPI");
    recover(admin, no, big, UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("WARNINGS_NOT_ACKNOWLEDGED"));
    big.put("acknowledgedWarnings", List.of("RECOVERY_EXCEEDS_WRITTEN_OFF"));
    JsonNode second =
        body(recover(admin, no, big, UUID.randomUUID()).andExpect(status().isCreated()))
            .get("data");
    assertThat(second.get("paidInto").asText()).isEqualTo("BANK");
    assertThat(journal(second.get("receiptNumber").asText(), false))
        .containsExactly("1100:-:7000.00:0.00", "4200:" + no + ":0.00:7000.00");

    JsonNode summary =
        body(call(get("/api/v1/loans/" + no + "/recoveries").with(bearer(admin)))).get("data");
    assertThat(summary.get("principalWrittenOff").asText()).isEqualTo("4000.00");
    assertThat(summary.get("interestWaived").asText()).isEqualTo("4000.00");
    assertThat(summary.get("recovered").asText()).isEqualTo("8500.00");
    assertThat(summary.get("recoveries")).hasSize(2);
    call(get("/api/v1/recoveries?q=" + no).with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(2))
        .andExpect(jsonPath("$.meta.totalElements").value(2));
    call(get("/api/v1/recoveries/" + first).with(bearer(admin)))
        .andExpect(jsonPath("$.data.notes").value("Paid by the customer's brother"));

    // The printable receipt.
    byte[] pdf =
        call(get("/api/v1/recoveries/" + first + "/receipt.pdf").with(bearer(admin)))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
    assertThat(ReportFixtures.pdfText(pdf))
        .contains("RECOVERY RECEIPT")
        .contains(first)
        .contains(no + " (written off)")
        .contains("₹1,500.00")
        .doesNotContain("Balance after");

    // Reversal: the opposite journal, dated today, once.
    UUID reverseKey = UUID.randomUUID();
    JsonNode reversed =
        body(reverse(admin, first, reverseKey).andExpect(status().isOk())).get("data");
    assertThat(reversed.get("status").asText()).isEqualTo("REVERSED");
    assertThat(reversed.at("/reversal/reason").asText()).isEqualTo("Entered twice by mistake");
    assertThat(journal(first, true))
        .containsExactly("4200:" + no + ":1500.00:0.00", "1000:-:0.00:1500.00");
    reverse(admin, first, reverseKey).andExpect(header().string("Idempotent-Replayed", "true"));
    reverse(admin, first, UUID.randomUUID())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("RECOVERY_ALREADY_REVERSED"));
    assertThat(balance(no, "4200")).isEqualByComparingTo("7000.00");
    call(get("/api/v1/loans/" + no + "/recoveries").with(bearer(admin)))
        .andExpect(jsonPath("$.data.recovered").value("7000.00"));
    assertThat(
            auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("RECOVERY", first).stream()
                .map(AuditLog::getAction))
        .containsExactly("RECOVERY_POSTED", "RECOVERY_REVERSED");

    // The nightly reconciliation agrees with the books.
    assertThat(reconciliation.run().checks())
        .filteredOn(c -> List.of("WRITE_OFF_BY_LOAN", "RECOVERY_BY_LOAN").contains(c.code()))
        .hasSize(2)
        .allMatch(c -> c.passed());

    // Database guards.
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
    assertRefused(
        "append-only",
        "UPDATE loan_recoveries SET amount = 1 WHERE receipt_number = ?",
        second.get("receiptNumber").asText());
    assertRefused("append-only", "DELETE FROM loan_recoveries WHERE receipt_number = ?", first);
    Customer other = createCustomer("Someone Else");
    assertRefused(
        "written-off loan of its customer",
        "INSERT INTO loan_recoveries (receipt_number, loan_id, customer_id, recovery_date, amount,"
            + " method, cash_account_id, created_by)"
            + " SELECT 'RC-TEST-1', l.id, ?, ?, 10, 'CASH',"
            + " (SELECT id FROM ledger_accounts WHERE code = '1000'), l.written_off_by"
            + " FROM loan_accounts l WHERE l.loan_number = ?",
        other.getId(),
        java.sql.Date.valueOf(today),
        no);
    assertRefused(
        "wrong account",
        "INSERT INTO loan_recoveries (receipt_number, loan_id, customer_id, recovery_date, amount,"
            + " method, cash_account_id, created_by)"
            + " SELECT 'RC-TEST-2', l.id, l.customer_id, ?, 10, 'UPI',"
            + " (SELECT id FROM ledger_accounts WHERE code = '1000'), l.written_off_by"
            + " FROM loan_accounts l WHERE l.loan_number = ?",
        java.sql.Date.valueOf(today),
        no);
    assertRefused(
        "already used by a collection",
        "INSERT INTO loan_recoveries (receipt_number, loan_id, customer_id, recovery_date, amount,"
            + " method, cash_account_id, created_by)"
            + " SELECT ?, l.id, l.customer_id, ?, 10, 'CASH',"
            + " (SELECT id FROM ledger_accounts WHERE code = '1000'), l.written_off_by"
            + " FROM loan_accounts l WHERE l.loan_number = ?",
        collection,
        java.sql.Date.valueOf(today),
        no);
    assertRefused(
        "has no RECOVERY journal",
        "INSERT INTO loan_recoveries (receipt_number, loan_id, customer_id, recovery_date, amount,"
            + " method, cash_account_id, created_by)"
            + " SELECT 'RC-TEST-3', l.id, l.customer_id, ?, 10, 'CASH',"
            + " (SELECT id FROM ledger_accounts WHERE code = '1000'), l.written_off_by"
            + " FROM loan_accounts l WHERE l.loan_number = ?",
        java.sql.Date.valueOf(today),
        no);
  }

  @Test
  void onlyAdminsRecordViewOrReverseRecoveries() throws Exception {
    String no = createLoan();
    writeOff(no);
    String receipt =
        body(recover(admin, no, recovery("500.00", "CASH"), UUID.randomUUID())
                .andExpect(status().isCreated()))
            .at("/data/receiptNumber")
            .asText();

    recover(mine, no, recovery("100.00", "CASH"), UUID.randomUUID())
        .andExpect(status().isForbidden());
    call(get("/api/v1/loans/" + no + "/recoveries").with(bearer(mine)))
        .andExpect(status().isForbidden());
    call(get("/api/v1/recoveries").with(bearer(mine))).andExpect(status().isForbidden());
    call(get("/api/v1/recoveries/" + receipt).with(bearer(mine))).andExpect(status().isForbidden());
    call(get("/api/v1/recoveries/" + receipt + "/receipt.pdf").with(bearer(mine)))
        .andExpect(status().isForbidden());
    reverse(mine, receipt, UUID.randomUUID()).andExpect(status().isForbidden());
    // A recovery receipt is not a collection: the collection endpoints do not know it.
    call(get("/api/v1/collections/" + receipt).with(bearer(admin)))
        .andExpect(status().isNotFound());

    recover(admin, "DL-1999-99999", recovery("100.00", "CASH"), UUID.randomUUID())
        .andExpect(status().isNotFound());
    recover(admin, no, recovery("100.00", "CASH"), null).andExpect(status().isBadRequest());
    call(get("/api/v1/recoveries/RC-000000-0000").with(bearer(admin)))
        .andExpect(status().isNotFound());
  }
}
