package com.theroyal.collection;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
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
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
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
 * Collections (spec §5, §13): FIFO allocation, principal first, journals and cash accounts,
 * receipts, back-dating, idempotency, scope, reversals and reversal requests, and the integrity
 * rules the database enforces on its own.
 */
class CollectionIT extends IntegrationTest {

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
    customer = createCustomer("Sunita Devi");
    assign(collector, customer);
    mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);
  }

  // ------------------------------------------------------------------ helpers

  /** ₹20,000 → ₹24,000 over 120 days (₹200/day), disbursed {@code daysBack} days ago. */
  String loan(int daysBack) throws Exception {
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
    return body(call(post("/api/v1/loans/daily")
                .with(bearer(admin))
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON)
                .content(toJson(body)))
            .andExpect(status().isCreated()))
        .get("data")
        .get("loanNumber")
        .asText();
  }

  static Map<String, Object> pay(String loanNo, String amount, String method) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("loanNumber", loanNo);
    body.put("amount", amount);
    body.put("method", method);
    return body;
  }

  ResultActions collect(String token, Map<String, Object> body, UUID key) throws Exception {
    return call(
        post("/api/v1/collections")
            .with(bearer(token))
            .header("Idempotency-Key", key.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body)));
  }

  /** Records a collection and returns {@code data} (receipt, loan, fullyPaid). */
  JsonNode collected(String token, Map<String, Object> body) throws Exception {
    return body(collect(token, body, UUID.randomUUID()).andExpect(status().isCreated()))
        .get("data");
  }

  /** The preview takes only loan, amount and date (no method, reference or notes). */
  ResultActions preview(String token, Map<String, Object> body) throws Exception {
    Map<String, Object> previewBody = new LinkedHashMap<>(body);
    previewBody.remove("method");
    return call(postJson("/api/v1/collections/preview", toJson(previewBody)).bearer(token));
  }

  ResultActions reverse(String receipt, String reason, UUID key) throws Exception {
    return call(
        post("/api/v1/collections/" + receipt + "/reverse")
            .with(bearer(admin))
            .header("Idempotency-Key", key.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(Map.of("reason", reason))));
  }

  ResultActions requestReversal(String token, String receipt, String reason) throws Exception {
    return call(
        postJson(
                "/api/v1/collections/" + receipt + "/reversal-requests",
                toJson(Map.of("reason", reason)))
            .bearer(token));
  }

  /** The journal lines of a payment, as "code:debit:credit". */
  List<String> journal(String receipt, String txnType) {
    return jdbc.queryForList(
        "SELECT a.code || ':' || e.debit || ':' || e.credit FROM ledger_entries e"
            + " JOIN ledger_accounts a ON a.id = e.account_id"
            + " JOIN ledger_journals j ON j.id = e.journal_id"
            + " JOIN payments p ON p.id = j.payment_id"
            + " WHERE p.receipt_number = ? AND j.txn_type = ? ORDER BY e.id",
        String.class,
        receipt,
        txnType);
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

  /** The collector's cash-in-hand account, created with their first cash collection. */
  String employeeCashCode() {
    return jdbc.queryForObject(
        "SELECT code FROM ledger_accounts WHERE employee_id = ?", String.class, collector.getId());
  }

  // ------------------------------------------------------------------ tests

  @Test
  void collectorPaysArrearsFirstIntoTheirCashInHand() throws Exception {
    // Disbursed 3 days ago: installments due 2 days ago, yesterday and today (Q-39).
    String loanNo = loan(3);

    JsonNode pending =
        body(call(get("/api/v1/me/collections/pending").with(bearer(mine)))).get("data");
    assertThat(pending.get("count").asInt()).isEqualTo(1);
    assertThat(pending.get("totalPending").asText()).isEqualTo("400.00");
    assertThat(pending.get("items").get(0).get("missedInstallments").asInt()).isEqualTo(2);
    assertThat(pending.get("items").get(0).get("oldestUnpaidDueDate").asText())
        .isEqualTo(today.minusDays(2).toString());
    JsonNode before = body(call(get("/api/v1/me/collections/today").with(bearer(mine))));
    assertThat(before.at("/data/items/0/state").asText()).isEqualTo("TO_COLLECT");
    assertThat(before.at("/data/summary/target").asText()).isEqualTo("600.00");

    // The preview shows the allocation and saves nothing (D-28).
    JsonNode p =
        body(preview(mine, pay(loanNo, "500.00", "CASH")).andExpect(status().isOk())).get("data");
    JsonNode lines = p.get("allocations");
    assertThat(lines).hasSize(3);
    assertThat(lines.get(0).get("kind").asText()).isEqualTo("ARREARS");
    assertThat(lines.get(0).get("dueDate").asText()).isEqualTo(today.minusDays(2).toString());
    assertThat(lines.get(0).get("settles").asBoolean()).isTrue();
    assertThat(lines.get(2).get("kind").asText()).isEqualTo("DUE_TODAY");
    assertThat(lines.get(2).get("amount").asText()).isEqualTo("100.00");
    assertThat(lines.get(2).get("settles").asBoolean()).isFalse();
    assertThat(p.at("/clears/arrearsInstallments").asInt()).isEqualTo(2);
    assertThat(p.at("/clears/arrearsAmount").asText()).isEqualTo("400.00");
    assertThat(p.at("/before/arrears").asText()).isEqualTo("400.00");
    assertThat(p.at("/after/arrears").asText()).isEqualTo("0.00");
    assertThat(p.at("/after/totalOutstanding").asText()).isEqualTo("23500.00");
    assertThat(p.get("summary").asText())
        .isEqualTo("Pays ₹400.00 of pending dues (2 days) and ₹100.00 for today.");
    assertThat(jdbc.queryForObject("SELECT count(*) FROM payments", Long.class)).isZero();

    JsonNode result = collected(mine, pay(loanNo, "500.00", "CASH"));
    JsonNode receipt = result.get("receipt");
    String receiptNo = receipt.get("receiptNumber").asText();
    assertThat(receiptNo)
        .matches("RC-" + today.format(DateTimeFormatter.ofPattern("yyMMdd")) + "-\\d{4}");
    assertThat(receipt.get("status").asText()).isEqualTo("POSTED");
    assertThat(receipt.get("amount").asText()).isEqualTo("500.00");
    assertThat(receipt.get("outstandingAfter").asText()).isEqualTo("23500.00");
    assertThat(receipt.get("collectedByMe").asBoolean()).isTrue();
    assertThat(receipt.get("allocations")).hasSize(3);
    // Collectors never see the principal/interest split (docs/04).
    assertThat(receipt.has("principalPortion")).isFalse();
    assertThat(result.at("/loan/totalOutstanding").asText()).isEqualTo("23500.00");
    assertThat(result.at("/loan/arrears").asText()).isEqualTo("0.00");
    assertThat(result.get("fullyPaid").asBoolean()).isFalse();

    // Cash collected by an employee goes to their own cash-in-hand account (Q-14).
    assertThat(journal(receiptNo, "COLLECTION"))
        .containsExactly(employeeCashCode() + ":500.00:0.00", "1200:0.00:500.00");
    assertThat(
            jdbc.queryForMap(
                "SELECT parent_code, employee_id FROM ledger_accounts WHERE code = ?",
                employeeCashCode()))
        .containsEntry("parent_code", "1010")
        .containsEntry("employee_id", collector.getId());
    List<Map<String, Object>> rows =
        jdbc.queryForList(
            "SELECT i.seq, i.allocated_amount, i.settled_on FROM loan_installments i"
                + " JOIN loan_accounts l ON l.id = i.loan_id WHERE l.loan_number = ?"
                + " AND i.seq <= 3 ORDER BY i.seq",
            loanNo);
    assertThat((BigDecimal) rows.get(0).get("allocated_amount")).isEqualByComparingTo("200");
    assertThat(rows.get(0).get("settled_on").toString()).isEqualTo(today.toString());
    assertThat((BigDecimal) rows.get(2).get("allocated_amount")).isEqualByComparingTo("100");
    assertThat(rows.get(2).get("settled_on")).isNull();
    assertThat(
            jdbc.queryForMap(
                "SELECT total_collected, total_outstanding, arrears_amount FROM loan_accounts"
                    + " WHERE loan_number = ?",
                loanNo))
        .satisfies(m -> {
          assertThat((BigDecimal) m.get("total_collected")).isEqualByComparingTo("500");
          assertThat((BigDecimal) m.get("total_outstanding")).isEqualByComparingTo("23500");
          assertThat((BigDecimal) m.get("arrears_amount")).isEqualByComparingTo("0");
        });
    assertThat(
            auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("PAYMENT", receiptNo).stream()
                .map(AuditLog::getAction))
        .containsExactly("PAYMENT_POSTED");

    // A second payment the same day: the next receipt number, today's installment settled.
    String second =
        collected(mine, pay(loanNo, "100.00", "CASH")).at("/receipt/receiptNumber").asText();
    assertThat(Long.parseLong(second.substring(10)))
        .isEqualTo(Long.parseLong(receiptNo.substring(10)) + 1);

    JsonNode after = body(call(get("/api/v1/me/collections/today").with(bearer(mine))));
    assertThat(after.at("/data/items/0/state").asText()).isEqualTo("DONE");
    assertThat(after.at("/data/items/0/collectedToday").asText()).isEqualTo("600.00");
    assertThat(after.at("/data/summary/receipts").asInt()).isEqualTo(2);
    assertThat(after.at("/data/summary/remaining").asText()).isEqualTo("0.00");
    call(get("/api/v1/me/collections/pending").with(bearer(mine)))
        .andExpect(jsonPath("$.data.count").value(0));
    call(get("/api/v1/me/collections").with(bearer(mine)))
        .andExpect(jsonPath("$.data.length()").value(2))
        .andExpect(jsonPath("$.data[0].receiptNumber").value(second));
    call(get("/api/v1/loans/" + loanNo + "/payments").with(bearer(mine)))
        .andExpect(jsonPath("$.data.length()").value(2));

    // Every deferred integrity rule holds for what was written.
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }

  @Test
  void aRetryReplaysTheFirstReceiptAndAReusedKeyIsRefused() throws Exception {
    String loanNo = loan(0);
    UUID key = UUID.randomUUID();
    String receipt =
        body(collect(mine, pay(loanNo, "200.00", "CASH"), key)
                .andExpect(status().isCreated())
                .andExpect(header().string("Idempotent-Replayed", "false")))
            .at("/data/receipt/receiptNumber")
            .asText();
    collect(mine, pay(loanNo, "200.00", "CASH"), key)
        .andExpect(status().isCreated())
        .andExpect(header().string("Idempotent-Replayed", "true"))
        .andExpect(jsonPath("$.data.receipt.receiptNumber").value(receipt));
    collect(mine, pay(loanNo, "300.00", "CASH"), key)
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("IDEMPOTENCY_KEY_REUSED"));
    call(postJson("/api/v1/collections", toJson(pay(loanNo, "200.00", "CASH"))).bearer(mine))
        .andExpect(status().isBadRequest());
    assertThat(jdbc.queryForObject("SELECT count(*) FROM payments", Long.class)).isEqualTo(1);
  }

  @Test
  void adminAccountsMethodsBackdatingAndLists() throws Exception {
    String loanNo = loan(5);

    String cash =
        collected(admin, pay(loanNo, "200.00", "CASH")).at("/receipt/receiptNumber").asText();
    assertThat(journal(cash, "COLLECTION")).containsExactly("1000:200.00:0.00", "1200:0.00:200.00");

    preview(admin, pay(loanNo, "200.00", "UPI")).andExpect(status().isOk());
    collect(admin, pay(loanNo, "200.00", "UPI"), UUID.randomUUID())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("referenceNo"));
    Map<String, Object> upi = pay(loanNo, "200.00", "UPI");
    upi.put("referenceNo", "UTR998877");
    JsonNode upiReceipt = collected(admin, upi).get("receipt");
    assertThat(upiReceipt.get("referenceNo").asText()).isEqualTo("UTR998877");
    assertThat(upiReceipt.get("principalPortion").asText()).isEqualTo("200.00");
    assertThat(upiReceipt.get("interestPortion").asText()).isEqualTo("0.00");
    assertThat(journal(upiReceipt.get("receiptNumber").asText(), "COLLECTION"))
        .containsExactly("1100:200.00:0.00", "1200:0.00:200.00");

    // Back-dating: admin only, with a reason (Q-30); the journal carries the payment date.
    Map<String, Object> late = pay(loanNo, "200.00", "CASH");
    late.put("paymentDate", today.minusDays(2).toString());
    collect(admin, late, UUID.randomUUID())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("backdateReason"));
    late.put("backdateReason", "Collected on the route, entered late");
    JsonNode backdated = collected(admin, late).get("receipt");
    assertThat(backdated.get("backdated").asBoolean()).isTrue();
    assertThat(backdated.get("paymentDate").asText()).isEqualTo(today.minusDays(2).toString());
    assertThat(
            jdbc.queryForObject(
                "SELECT j.txn_date FROM ledger_journals j JOIN payments p ON p.id = j.payment_id"
                    + " WHERE p.receipt_number = ?",
                LocalDate.class,
                backdated.get("receiptNumber").asText()))
        .isEqualTo(today.minusDays(2));

    Map<String, Object> reasonToday = pay(loanNo, "200.00", "CASH");
    reasonToday.put("backdateReason", "not back-dated");
    collect(admin, reasonToday, UUID.randomUUID()).andExpect(status().isBadRequest());
    Map<String, Object> future = pay(loanNo, "200.00", "CASH");
    future.put("paymentDate", today.plusDays(1).toString());
    collect(admin, future, UUID.randomUUID())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("paymentDate"));
    Map<String, Object> beforeLoan = pay(loanNo, "200.00", "CASH");
    beforeLoan.put("paymentDate", today.minusDays(6).toString());
    beforeLoan.put("backdateReason", "too early");
    collect(admin, beforeLoan, UUID.randomUUID())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("paymentDate"));
    Map<String, Object> employeeLate = pay(loanNo, "200.00", "CASH");
    employeeLate.put("paymentDate", today.minusDays(1).toString());
    employeeLate.put("backdateReason", "forgot yesterday");
    collect(mine, employeeLate, UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("BACKDATE_NOT_ALLOWED"));

    // Admin list (A-12): today by default, filters, search.
    call(get("/api/v1/collections").with(bearer(admin)))
        .andExpect(jsonPath("$.meta.totalElements").value(2));
    call(get("/api/v1/collections")
            .param("from", today.minusDays(7).toString())
            .param("to", today.toString())
            .with(bearer(admin)))
        .andExpect(jsonPath("$.meta.totalElements").value(3));
    call(get("/api/v1/collections")
            .param("preset", "MONTH")
            .param("method", "UPI")
            .with(bearer(admin)))
        .andExpect(jsonPath("$.meta.totalElements").value(1))
        .andExpect(jsonPath("$.data[0].method").value("UPI"));
    call(get("/api/v1/collections").param("q", "sunita").with(bearer(admin)))
        .andExpect(jsonPath("$.data[0].customerName").value("Sunita Devi"));
    call(get("/api/v1/collections")
            .param("employeeId", collector.getPublicId().toString())
            .with(bearer(admin)))
        .andExpect(jsonPath("$.meta.totalElements").value(0));
    call(get("/api/v1/collections")
            .param("from", today.toString())
            .param("to", today.minusDays(1).toString())
            .with(bearer(admin)))
        .andExpect(status().isBadRequest());
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }

  @Test
  void principalFirstAndAReversalUndoTheSplit() throws Exception {
    String loanNo = loan(0);
    // TV-11: ₹19,900 is all principal.
    JsonNode first = collected(admin, pay(loanNo, "19900.00", "CASH")).get("receipt");
    assertThat(first.get("principalPortion").asText()).isEqualTo("19900.00");
    assertThat(first.get("interestPortion").asText()).isEqualTo("0.00");
    // TV-12: the next ₹300 crosses the principal: ₹100 principal, ₹200 interest income.
    JsonNode second = collected(admin, pay(loanNo, "300.00", "CASH")).get("receipt");
    String receipt = second.get("receiptNumber").asText();
    assertThat(second.get("principalPortion").asText()).isEqualTo("100.00");
    assertThat(second.get("interestPortion").asText()).isEqualTo("200.00");
    assertThat(journal(receipt, "COLLECTION"))
        .containsExactly("1000:300.00:0.00", "1200:0.00:100.00", "4000:0.00:200.00");
    call(get("/api/v1/loans/" + loanNo).with(bearer(admin)))
        .andExpect(jsonPath("$.data.principalOutstanding").value("0.00"))
        .andExpect(jsonPath("$.data.interestRecognized").value("200.00"));

    // TV-13: reversal, with a reason, undoes exactly that payment's split.
    reverse(receipt, "no", UUID.randomUUID()).andExpect(status().isBadRequest());
    UUID key = UUID.randomUUID();
    JsonNode reversed =
        body(reverse(receipt, "Entered twice by mistake", key).andExpect(status().isCreated()))
            .get("data");
    assertThat(reversed.get("status").asText()).isEqualTo("REVERSED");
    assertThat(reversed.at("/reversal/reason").asText()).isEqualTo("Entered twice by mistake");
    assertThat(journal(receipt, "COLLECTION_REVERSAL"))
        .containsExactly("1200:100.00:0.00", "4000:200.00:0.00", "1000:0.00:300.00");
    assertThat(
            jdbc.queryForObject(
                "SELECT r.reversal_of_journal_id = c.id AND r.txn_date = ?"
                    + " FROM ledger_journals r JOIN ledger_journals c ON c.payment_id = r.payment_id"
                    + " JOIN payments p ON p.id = r.payment_id WHERE p.receipt_number = ?"
                    + " AND r.txn_type = 'COLLECTION_REVERSAL' AND c.txn_type = 'COLLECTION'",
                Boolean.class,
                today,
                receipt))
        .isTrue();
    assertThat(
            jdbc.queryForMap(
                "SELECT principal_delta, interest_delta FROM payment_reversals r"
                    + " JOIN payments p ON p.id = r.payment_id WHERE p.receipt_number = ?",
                receipt))
        .satisfies(m -> {
          assertThat((BigDecimal) m.get("principal_delta")).isEqualByComparingTo("-100");
          assertThat((BigDecimal) m.get("interest_delta")).isEqualByComparingTo("-200");
        });
    call(get("/api/v1/loans/" + loanNo).with(bearer(admin)))
        .andExpect(jsonPath("$.data.principalOutstanding").value("100.00"))
        .andExpect(jsonPath("$.data.interestRecognized").value("0.00"))
        .andExpect(jsonPath("$.data.balances.totalCollected").value("19900.00"))
        .andExpect(jsonPath("$.data.balances.totalOutstanding").value("4100.00"));
    // The ledger agrees with the loan: receivable = principal outstanding, income = recognized.
    assertThat(balance(loanNo, "1200")).isEqualByComparingTo("100.00");
    assertThat(balance(loanNo, "4000")).isEqualByComparingTo("0.00");
    assertThat(
            jdbc.queryForObject(
                "SELECT sum(i.allocated_amount) FROM loan_installments i"
                    + " JOIN loan_accounts l ON l.id = i.loan_id WHERE l.loan_number = ?",
                BigDecimal.class,
                loanNo))
        .isEqualByComparingTo("19900.00");

    reverse(receipt, "Entered twice by mistake", key)
        .andExpect(status().isCreated())
        .andExpect(header().string("Idempotent-Replayed", "true"));
    reverse(receipt, "Entered twice by mistake", UUID.randomUUID())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("PAYMENT_ALREADY_REVERSED"));
    assertThat(
            auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("PAYMENT", receipt).stream()
                .map(AuditLog::getAction))
        .containsExactly("PAYMENT_POSTED", "PAYMENT_REVERSED");
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }

  @Test
  void overpaymentIsRefusedAndFullPaymentIsReadyToClose() throws Exception {
    String loanNo = loan(0);
    collect(admin, pay(loanNo, "24000.01", "CASH"), UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("PAYMENT_EXCEEDS_OUTSTANDING"));

    JsonNode p = body(preview(admin, pay(loanNo, "24000.00", "CASH"))).get("data");
    assertThat(p.get("fullyPaidAfter").asBoolean()).isTrue();
    assertThat(p.get("summary").asText()).endsWith("The loan will be fully paid.");

    JsonNode result = collected(admin, pay(loanNo, "24000.00", "CASH"));
    assertThat(result.get("fullyPaid").asBoolean()).isTrue();
    assertThat(result.at("/loan/totalOutstanding").asText()).isEqualTo("0.00");
    assertThat(result.at("/receipt/interestPortion").asText()).isEqualTo("4000.00");
    assertThat(
            jdbc.queryForObject(
                "SELECT ready_to_close FROM loan_accounts WHERE loan_number = ?",
                Boolean.class,
                loanNo))
        .isTrue();
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM notifications WHERE type = 'READY_TO_CLOSE' AND link = ?",
                Long.class,
                "/admin/loans/daily/" + loanNo))
        .isPositive();
    collect(admin, pay(loanNo, "1.00", "CASH"), UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("PAYMENT_EXCEEDS_OUTSTANDING"));

    // Still ACTIVE until an admin closes it, so the customer cannot be deactivated.
    call(post("/api/v1/customers/" + customer.getPublicId() + "/deactivate").with(bearer(admin)))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("CUSTOMER_HAS_ACTIVE_LOAN"));
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }

  @Test
  void collectorsWorkOnlyInTheirScopeAndReceiptsFollowIt() throws Exception {
    String loanNo = loan(0);
    Employee other = createEmployee();
    String stranger = tokenFor(users.findById(other.getUser().getId()).orElseThrow(), PASSWORD);

    preview(stranger, pay(loanNo, "200.00", "CASH")).andExpect(status().isNotFound());
    UUID key = UUID.randomUUID();
    collect(stranger, pay(loanNo, "200.00", "CASH"), key).andExpect(status().isNotFound());
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM idempotency_keys WHERE key = ?", Long.class, key))
        .isZero();
    assertThat(
            auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("LOAN", loanNo).stream()
                .map(AuditLog::getAction))
        .contains("ACCESS_DENIED_SCOPE");

    String receipt =
        collected(mine, pay(loanNo, "200.00", "CASH")).at("/receipt/receiptNumber").asText();
    call(get("/api/v1/collections/" + receipt).with(bearer(stranger)))
        .andExpect(status().isNotFound());
    call(get("/api/v1/collections/" + receipt + "/receipt.pdf").with(bearer(stranger)))
        .andExpect(status().isNotFound())
        .andExpect(jsonPath("$.error.code").value("NOT_FOUND"));
    byte[] pdf =
        call(get("/api/v1/collections/" + receipt + "/receipt.pdf").with(bearer(mine)))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PDF))
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
    assertThat(new String(pdf, 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");

    JsonNode asCollector = body(call(get("/api/v1/collections/" + receipt).with(bearer(mine))));
    assertThat(asCollector.at("/data/principalPortion").isMissingNode()).isTrue();
    JsonNode asAdmin = body(call(get("/api/v1/collections/" + receipt).with(bearer(admin))));
    assertThat(asAdmin.at("/data/principalPortion").asText()).isEqualTo("200.00");
    assertThat(asAdmin.at("/data/collectedBy").asText()).isNotBlank();
    assertThat(asAdmin.at("/data/collectedByMe").asBoolean()).isFalse();

    // Admin-only collection endpoints.
    call(get("/api/v1/collections").with(bearer(mine))).andExpect(status().isForbidden());
    call(get("/api/v1/reversal-requests").with(bearer(mine))).andExpect(status().isForbidden());
    call(post("/api/v1/collections/" + receipt + "/reverse")
            .with(bearer(mine))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(Map.of("reason", "Wrong customer"))))
        .andExpect(status().isForbidden());
  }

  @Test
  void reversalRequestsAreApprovedOrRejectedByAnAdmin() throws Exception {
    String loanNo = loan(0);
    String a = collected(mine, pay(loanNo, "200.00", "CASH")).at("/receipt/receiptNumber").asText();
    String b = collected(mine, pay(loanNo, "200.00", "CASH")).at("/receipt/receiptNumber").asText();
    Employee other = createEmployee();
    String stranger = tokenFor(users.findById(other.getUser().getId()).orElseThrow(), PASSWORD);

    requestReversal(mine, a, "bad").andExpect(status().isBadRequest());
    JsonNode request =
        body(requestReversal(mine, a, "Customer paid ₹100, typed ₹200")
                .andExpect(status().isCreated()))
            .get("data");
    assertThat(request.get("status").asText()).isEqualTo("PENDING");
    assertThat(request.get("receiptNumber").asText()).isEqualTo(a);
    requestReversal(mine, a, "Customer paid ₹100, typed ₹200")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("REVERSAL_ALREADY_REQUESTED"));
    requestReversal(stranger, a, "Not my receipt at all").andExpect(status().isNotFound());
    call(get("/api/v1/reversal-requests").with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].id").value(request.get("id").asText()));
    call(get("/api/v1/me/requests").with(bearer(mine)))
        .andExpect(jsonPath("$.data.reversals.length()").value(1))
        .andExpect(jsonPath("$.data.topups.length()").value(0));
    call(get("/api/v1/collections/" + a).with(bearer(mine)))
        .andExpect(jsonPath("$.data.pendingReversalRequestId").value(request.get("id").asText()));

    String id = request.get("id").asText();
    call(postJson("/api/v1/reversal-requests/" + id + "/reject", "{}").bearer(admin))
        .andExpect(status().isBadRequest());
    call(postJson(
                "/api/v1/reversal-requests/" + id + "/reject",
                toJson(Map.of("note", "The ledger book shows ₹200")))
            .bearer(admin))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.status").value("REJECTED"));
    call(postJson("/api/v1/reversal-requests/" + id + "/reject", toJson(Map.of("note", "again")))
            .bearer(admin))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("REQUEST_ALREADY_DECIDED"));
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM notifications WHERE user_id = ? AND title = ?",
                Long.class,
                collector.getUser().getId(),
                "Reversal rejected: " + a))
        .isEqualTo(1);

    // Asked again, then approved: approving reverses the payment.
    String id2 =
        body(requestReversal(mine, a, "Checked again with the customer")).at("/data/id").asText();
    UUID key = UUID.randomUUID();
    call(post("/api/v1/reversal-requests/" + id2 + "/approve")
            .with(bearer(admin))
            .header("Idempotency-Key", key.toString()))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.data.status").value("APPROVED"))
        .andExpect(jsonPath("$.data.paymentStatus").value("REVERSED"));
    assertThat(journal(a, "COLLECTION_REVERSAL"))
        .containsExactly("1200:200.00:0.00", employeeCashCode() + ":0.00:200.00");
    assertThat(
            jdbc.queryForObject(
                "SELECT r.request_id IS NOT NULL FROM payment_reversals r"
                    + " JOIN payments p ON p.id = r.payment_id WHERE p.receipt_number = ?",
                Boolean.class,
                a))
        .isTrue();
    call(post("/api/v1/reversal-requests/" + id2 + "/approve")
            .with(bearer(admin))
            .header("Idempotency-Key", UUID.randomUUID().toString()))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("REQUEST_ALREADY_DECIDED"));

    // A direct reversal also settles a waiting request.
    String id3 = body(requestReversal(mine, b, "Wrong customer selected")).at("/data/id").asText();
    reverse(b, "Wrong customer selected", UUID.randomUUID()).andExpect(status().isCreated());
    assertThat(
            jdbc.queryForObject(
                "SELECT status FROM reversal_requests WHERE public_id = ?::uuid",
                String.class,
                id3))
        .isEqualTo("APPROVED");
    requestReversal(mine, b, "Once more please")
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("PAYMENT_ALREADY_REVERSED"));
    call(get("/api/v1/loans/" + loanNo).with(bearer(admin)))
        .andExpect(jsonPath("$.data.balances.totalCollected").value("0.00"));
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
  }

  @Test
  void paymentsCanOnlyChangeFromPostedToReversed() throws Exception {
    String receipt =
        collected(admin, pay(loan(0), "200.00", "CASH")).at("/receipt/receiptNumber").asText();
    assertThatThrownBy(
            () -> jdbc.update("UPDATE payments SET amount = 1 WHERE receipt_number = ?", receipt))
        .rootCause()
        .hasMessageContaining("append-only");
  }

  @Test
  void paymentsCannotBeDeleted() throws Exception {
    String receipt =
        collected(admin, pay(loan(0), "200.00", "CASH")).at("/receipt/receiptNumber").asText();
    assertThatThrownBy(() -> jdbc.update("DELETE FROM payments WHERE receipt_number = ?", receipt))
        .rootCause()
        .hasMessageContaining("append-only");
  }

  @Test
  void anAllocationThatDoesNotMatchThePaymentIsRefusedAtCommit() throws Exception {
    String loanNo = loan(0);
    String receipt =
        collected(admin, pay(loanNo, "200.00", "CASH")).at("/receipt/receiptNumber").asText();
    jdbc.update(
        "INSERT INTO payment_allocations (payment_id, installment_id, amount)"
            + " SELECT p.id, i.id, 50 FROM payments p JOIN loan_installments i"
            + " ON i.loan_id = p.loan_id WHERE p.receipt_number = ? AND i.seq = 5",
        receipt);
    assertThatThrownBy(() -> jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE"))
        .rootCause()
        .hasMessageContaining("allocates");
  }

  @Test
  void anInstallmentWhoseAllocatedAmountDriftsIsRefusedAtCommit() throws Exception {
    String loanNo = loan(0);
    collected(admin, pay(loanNo, "200.00", "CASH"));
    jdbc.update(
        "UPDATE loan_installments SET allocated_amount = allocated_amount - 1, settled_on = NULL"
            + " WHERE seq = 1 AND loan_id = (SELECT id FROM loan_accounts WHERE loan_number = ?)",
        loanNo);
    assertThatThrownBy(() -> jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE"))
        .rootCause()
        .hasMessageContaining("allocated amount does not match");
  }
}
