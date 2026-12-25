package com.theroyal.accounting;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.customer.entity.Customer;
import com.theroyal.employee.entity.Employee;
import com.theroyal.scheduler.service.ReconciliationChecks;
import com.theroyal.support.IntegrationTest;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;

/**
 * TV-26 (docs/05 §17): after any sequence of operations the books agree. Each run takes a fixed
 * seed, opens three back-dated daily loans and applies random operations through the API
 * (collections by the admin and by the collector, reversals, interest waivers, settlement with
 * closure, write-off, recovery and its reversal). A refusal by a business rule is a valid outcome
 * and is skipped. Afterwards every nightly reconciliation check must pass, and for each loan the
 * ledger must equal what the API reports: receivable 1200 = principal outstanding, interest 4000 =
 * interest recognised, outstanding = total − collected − waived − written off.
 *
 * <p>Rolled back like every IT (OD-6). The seeds are fixed, so a failure can be replayed exactly.
 */
class LedgerInvariantIT extends IntegrationTest {

  static final int STEPS = 24;

  @Autowired Clock clock;
  @Autowired ReconciliationChecks reconciliation;

  String admin;
  String mine;
  LocalDate today;
  Random random;
  final List<String> receipts = new ArrayList<>();
  final List<String> recoveries = new ArrayList<>();
  final List<String> log = new ArrayList<>();

  @ParameterizedTest(name = "seed {0}")
  @ValueSource(longs = {11L, 2026L, 90210L})
  void booksAgreeAfterRandomOperations(long seed) throws Exception {
    random = new Random(seed);
    admin = adminToken();
    today = LocalDate.now(clock);
    Employee collector = createEmployee();
    mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);

    List<String> loans = new ArrayList<>();
    for (int i = 0; i < 3; i++) {
      Customer customer = createCustomer("Invariant Customer " + unique(4));
      assign(collector, customer);
      loans.add(openLoan(customer, 20 + random.nextInt(60)));
    }

    for (int step = 0; step < STEPS; step++) {
      String loan = loans.get(random.nextInt(loans.size()));
      JsonNode l = loan(loan);
      String status = l.get("status").asText();
      int op = random.nextInt(100);
      if (status.equals("WRITTEN_OFF")) {
        if (op < 70 || recoveries.isEmpty()) recover(loan);
        else reverseRecovery(recoveries.get(random.nextInt(recoveries.size())));
      } else if (!status.equals("ACTIVE")) {
        log.add(step + " " + loan + " " + status + ": nothing to do");
      } else if (op < 50) {
        collect(loan, l, random.nextBoolean() ? mine : admin);
      } else if (op < 65 && !receipts.isEmpty()) {
        reverse(receipts.get(random.nextInt(receipts.size())));
      } else if (op < 77) {
        waive(loan, l);
      } else if (op < 87) {
        settleAndClose(loan, l);
      } else {
        writeOff(loan);
      }
    }

    var outcome = reconciliation.run();
    assertThat(outcome.mismatches()).as("seed %d, steps %s", seed, log).isEmpty();
    assertThat(outcome.mismatchCount()).isZero();

    for (String loanNo : loans) {
      JsonNode l = loan(loanNo);
      BigDecimal total = money(l, "totalPayable");
      BigDecimal collected = money(l.get("balances"), "totalCollected");
      BigDecimal waived = money(l, "interestWaived");
      BigDecimal writtenOff = money(l, "principalWrittenOff");
      BigDecimal outstanding = money(l.get("balances"), "totalOutstanding");
      assertThat(outstanding)
          .as("%s outstanding identity, steps %s", loanNo, log)
          .isEqualByComparingTo(total.subtract(collected).subtract(waived).subtract(writtenOff));
      assertThat(balance("1200", loanNo))
          .as("%s receivable 1200", loanNo)
          .isEqualByComparingTo(money(l, "principalOutstanding"));
      assertThat(credit("4000", loanNo).subtract(debit("4000", loanNo)))
          .as("%s interest 4000", loanNo)
          .isEqualByComparingTo(money(l, "interestRecognized"));
    }
    assertThat(
            jdbc.queryForObject(
                "SELECT count(*) FROM (SELECT j.id FROM ledger_journals j JOIN ledger_entries e"
                    + " ON e.journal_id = j.id GROUP BY j.id HAVING sum(e.debit) <> sum(e.credit)) x",
                Integer.class))
        .isZero();
  }

  // ------------------------------------------------------------------ operations

  String openLoan(Customer customer, int daysBack) throws Exception {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("customerId", customer.getPublicId().toString());
    body.put("principal", "20000.00");
    body.put("inputMode", "TOTAL");
    body.put("totalPayable", "24000.00");
    body.put("installmentCount", 120);
    body.put("disbursementMethod", random.nextBoolean() ? "CASH" : "UPI");
    body.put("disbursementDate", today.minusDays(daysBack).toString());
    body.put("acknowledgedWarnings", List.of("BACKDATED_DISBURSEMENT"));
    var r = send("/api/v1/loans/daily", admin, body, true);
    assertThat(r.getStatus()).as(r.getContentAsString()).isEqualTo(201);
    return json.readTree(r.getContentAsString()).at("/data/loanNumber").asText();
  }

  void collect(String loan, JsonNode l, String token) throws Exception {
    long owed = rupees(money(l.get("balances"), "totalOutstanding"));
    if (owed <= 0) return;
    long amount = 1 + random.nextLong(Math.min(owed, 3000));
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("loanNumber", loan);
    body.put("amount", amount + ".00");
    String method = random.nextInt(3) == 0 ? "UPI" : "CASH";
    body.put("method", method);
    if (!method.equals("CASH")) body.put("referenceNo", "UTR" + unique(8));
    var r = send("/api/v1/collections", token, body, true);
    note("collect " + amount + " on " + loan, r);
    if (r.getStatus() == 201) {
      receipts.add(
          json.readTree(r.getContentAsString()).at("/data/receipt/receiptNumber").asText());
    }
  }

  void reverse(String receipt) throws Exception {
    var r =
        send(
            "/api/v1/collections/" + receipt + "/reverse",
            admin,
            Map.of("reason", "Random invariant test reversal"),
            true);
    note("reverse " + receipt, r);
  }

  void waive(String loan, JsonNode l) throws Exception {
    long interest = rupees(money(l, "interestOutstanding"));
    if (interest <= 0) return;
    long amount = 1 + random.nextLong(Math.min(interest, 1500));
    var r =
        send(
            "/api/v1/loans/" + loan + "/waivers",
            admin,
            Map.of("amount", amount + ".00", "reason", "Random invariant test waiver"),
            true);
    note("waive " + amount + " on " + loan, r);
  }

  void settleAndClose(String loan, JsonNode l) throws Exception {
    BigDecimal principal = money(l, "principalOutstanding");
    BigDecimal owed = money(l.get("balances"), "totalOutstanding");
    if (owed.signum() == 0) return;
    // Between the principal still owed (so no write-off is needed) and everything owed.
    BigDecimal amount =
        principal.add(BigDecimal.valueOf(random.nextLong(rupees(owed.subtract(principal)) + 1)));
    if (amount.signum() == 0) return;
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("amount", amount.setScale(2).toPlainString());
    body.put("method", "CASH");
    body.put("reason", "Random invariant test settlement");
    body.put("close", true);
    var r = send("/api/v1/loans/" + loan + "/settle", admin, body, true);
    note("settle " + amount + " and close " + loan, r);
  }

  void writeOff(String loan) throws Exception {
    var r =
        send(
            "/api/v1/loans/" + loan + "/write-off",
            admin,
            Map.of("reason", "Random invariant test write-off"),
            true);
    note("write off " + loan, r);
  }

  void recover(String loan) throws Exception {
    long amount = 1 + random.nextLong(2000);
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("amount", amount + ".00");
    body.put("method", random.nextBoolean() ? "CASH" : "UPI");
    if (body.get("method").equals("UPI")) body.put("referenceNo", "UTR" + unique(8));
    body.put("acknowledgedWarnings", List.of("RECOVERY_EXCEEDS_WRITTEN_OFF"));
    var r = send("/api/v1/loans/" + loan + "/recoveries", admin, body, true);
    note("recover " + amount + " on " + loan, r);
    if (r.getStatus() == 201) {
      recoveries.add(json.readTree(r.getContentAsString()).at("/data/receiptNumber").asText());
    }
  }

  void reverseRecovery(String receipt) throws Exception {
    var r =
        send(
            "/api/v1/recoveries/" + receipt + "/reverse",
            admin,
            Map.of("reason", "Random invariant test recovery reversal"),
            true);
    note("reverse recovery " + receipt, r);
  }

  // ------------------------------------------------------------------ helpers

  /** A refusal (4xx with the error envelope) is a valid outcome; anything else fails the test. */
  void note(String what, MockHttpServletResponse r) throws Exception {
    log.add(what + " → " + r.getStatus());
    assertThat(r.getStatus()).as("%s: %s", what, r.getContentAsString()).isIn(200, 201, 409, 422);
  }

  MockHttpServletResponse send(String path, String token, Object body, boolean key)
      throws Exception {
    var request =
        post(path)
            .with(bearer(token))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body));
    if (key) request.header("Idempotency-Key", UUID.randomUUID().toString());
    return call(request).andReturn().getResponse();
  }

  JsonNode loan(String loanNo) throws Exception {
    return body(call(get("/api/v1/loans/" + loanNo).with(bearer(admin)))).get("data");
  }

  static BigDecimal money(JsonNode node, String field) {
    return new BigDecimal(node.get(field).asText());
  }

  static long rupees(BigDecimal amount) {
    return amount.setScale(0, java.math.RoundingMode.DOWN).longValueExact();
  }

  BigDecimal debit(String account, String loanNo) {
    return sum("e.debit", account, loanNo);
  }

  BigDecimal credit(String account, String loanNo) {
    return sum("e.credit", account, loanNo);
  }

  BigDecimal balance(String account, String loanNo) {
    return debit(account, loanNo).subtract(credit(account, loanNo));
  }

  BigDecimal sum(String column, String account, String loanNo) {
    return jdbc.queryForObject(
        "SELECT coalesce(sum("
            + column
            + "), 0) FROM ledger_entries e JOIN ledger_accounts a ON a.id = e.account_id"
            + " JOIN ledger_journals j ON j.id = e.journal_id JOIN loan_accounts l ON l.id ="
            + " coalesce(e.loan_id, j.loan_id) WHERE a.code = ? AND l.loan_number = ?",
        BigDecimal.class,
        account,
        loanNo);
  }
}
