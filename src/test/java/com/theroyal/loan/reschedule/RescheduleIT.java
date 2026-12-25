package com.theroyal.loan.reschedule;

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
import java.time.Clock;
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
 * Reschedule / extension (spec §9) and "reschedule for holiday" (D-51) through the API: the new
 * schedule version, what is owed staying the same, the arrears target rule, the database guards and
 * who may do it.
 */
class RescheduleIT extends IntegrationTest {

  @Autowired AuditLogRepository auditLogs;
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

  void pay(String loanNo, String amount) throws Exception {
    call(post("/api/v1/collections")
            .with(bearer(admin))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(Map.of("loanNumber", loanNo, "amount", amount, "method", "CASH"))))
        .andExpect(status().isCreated());
  }

  ResultActions preview(String token, String loanNo, Object body) throws Exception {
    return call(
        postJson("/api/v1/loans/" + loanNo + "/reschedule/preview", toJson(body)).bearer(token));
  }

  ResultActions reschedule(String token, String loanNo, Object body, UUID key) throws Exception {
    var request =
        post("/api/v1/loans/" + loanNo + "/reschedule")
            .with(bearer(token))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body));
    if (key != null) {
      request.header("Idempotency-Key", key.toString());
    }
    return call(request);
  }

  JsonNode loan(String loanNo) throws Exception {
    return body(call(get("/api/v1/loans/" + loanNo).with(bearer(admin)))).get("data");
  }

  JsonNode installments(String loanNo, boolean all) throws Exception {
    return body(call(
            get("/api/v1/loans/" + loanNo + "/installments?includeSuperseded=" + all)
                .with(bearer(admin))))
        .get("data");
  }

  List<String> audits(String action, String entityId) {
    return auditLogs.findAll().stream()
        .filter(a -> a.getAction().equals(action) && entityId.equals(a.getEntityId()))
        .map(AuditLog::getAction)
        .toList();
  }

  List<JsonNode> mineOnly(JsonNode result, List<String> loanNos) {
    List<JsonNode> out = new ArrayList<>();
    result
        .get("loans")
        .forEach(l -> {
          if (loanNos.contains(l.get("loanNumber").asText())) {
            out.add(l);
          }
        });
    return out;
  }

  java.math.BigDecimal dueInPeriod(LocalDate from, LocalDate to) throws Exception {
    return new java.math.BigDecimal(
        body(call(
                get("/api/v1/dashboard/admin/summary?from=" + from + "&to=" + to)
                    .with(bearer(admin))))
            .at("/data/period/dueInPeriod")
            .asText());
  }

  // ------------------------------------------------------------------ manual reschedule

  @Test
  void rescheduleReplacesTheFutureAndFoldsArrearsWithoutChangingWhatIsOwed() throws Exception {
    java.math.BigDecimal dueBefore = dueInPeriod(today.minusDays(9), today.minusDays(1));
    Map<String, Object> body = daily(customer("Rekha Yadav"));
    body.put("disbursementDate", today.minusDays(10).toString());
    body.put("acknowledgedWarnings", List.of("BACKDATED_DISBURSEMENT"));
    String no = create("daily", body);
    pay(no, "300.00"); // seq 1 paid, seq 2 part-paid (100); seq 3..9 unpaid; seq 10 due today

    // Defaults: today, the loan's ₹200, arrears kept.
    JsonNode p = body(preview(admin, no, Map.of()).andExpect(status().isOk())).get("data");
    assertThat(p.get("effectiveDate").asText()).isEqualTo(today.toString());
    assertThat(p.get("totalOutstanding").asText()).isEqualTo("23700.00");
    assertThat(p.get("arrears").asText()).isEqualTo("1500.00");
    assertThat(p.get("futureUnpaid").asText()).isEqualTo("22000.00");
    assertThat(p.get("segmentInstallments").asInt()).isEqualTo(110);
    assertThat(p.get("newExpectedEndDate").asText())
        .isEqualTo(p.get("currentExpectedEndDate").asText());
    assertThat(p.get("warnings"))
        .extracting(w -> w.get("code").asText())
        .containsExactly("LOAN_HAS_ARREARS");

    // Hardship: ₹150 a day, arrears folded in.
    Map<String, Object> terms = new LinkedHashMap<>();
    terms.put("installmentAmount", "150.00");
    terms.put("foldArrears", true);
    p = body(preview(admin, no, terms).andExpect(status().isOk())).get("data");
    assertThat(p.get("foldedInstallments").asInt()).isEqualTo(8);
    assertThat(p.get("foldedUnpaid").asText()).isEqualTo("1500.00");
    assertThat(p.get("segmentTotal").asText()).isEqualTo("23500.00");
    assertThat(p.get("segmentInstallments").asInt()).isEqualTo(157);
    assertThat(p.get("lastInstallmentAmount").asText()).isEqualTo("100.00");
    assertThat(p.get("firstDueDate").asText()).isEqualTo(today.plusDays(1).toString());
    assertThat(p.get("newExpectedEndDate").asText()).isEqualTo(today.plusDays(157).toString());
    assertThat(p.get("installmentCountAfter").asInt()).isEqualTo(159);
    assertThat(p.get("warnings"))
        .extracting(w -> w.get("code").asText())
        .containsExactly("PAID_INSTALLMENTS_REPLACED");

    // A reason is required; every warning must be acknowledged; a key is required.
    reschedule(admin, no, terms, UUID.randomUUID())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("reason"));
    terms.put("reason", "Customer's shop closed for a month, lower daily amount");
    reschedule(admin, no, terms, UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("WARNINGS_NOT_ACKNOWLEDGED"));
    terms.put("acknowledgedWarnings", List.of("PAID_INSTALLMENTS_REPLACED"));
    reschedule(admin, no, terms, null).andExpect(status().isBadRequest());

    UUID key = UUID.randomUUID();
    JsonNode done =
        body(reschedule(admin, no, terms, key)
                .andExpect(status().isOk())
                .andExpect(header().string("Idempotent-Replayed", "false")))
            .get("data");
    assertThat(done.get("scheduleVersion").asInt()).isEqualTo(2);
    reschedule(admin, no, terms, key)
        .andExpect(status().isOk())
        .andExpect(header().string("Idempotent-Replayed", "true"));

    JsonNode l = loan(no);
    assertThat(l.get("installmentAmount").asText()).isEqualTo("150.00");
    assertThat(l.get("totalPayable").asText()).isEqualTo("24000.00");
    assertThat(l.get("expectedEndDate").asText()).isEqualTo(today.plusDays(157).toString());
    JsonNode b = l.get("balances");
    assertThat(b.get("totalOutstanding").asText()).isEqualTo("23700.00");
    assertThat(b.get("arrears").asText()).isEqualTo("0.00");
    assertThat(b.get("delinquencyState").asText()).isEqualTo("CURRENT");
    assertThat(b.get("dueToday").asText()).isEqualTo("200.00");
    assertThat(installments(no, false)).hasSize(159);
    assertThat(installments(no, true)).hasSize(120 + 157);
    assertThat(audits("LOAN_RESCHEDULED", no)).hasSize(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT v.reason || ':' || v.effective_date || ':' || v.installment_count || ':'"
                    + " || v.segment_total FROM loan_schedule_versions v JOIN loan_accounts l"
                    + " ON l.id = v.loan_id WHERE l.loan_number = ? AND v.version_no = 2",
                String.class,
                no))
        .isEqualTo("RESCHEDULE:" + today + ":157:23500.00");

    // A folded arrear still counts on its due date (D-113): ₹1,800 fell due before today.
    assertThat(dueInPeriod(today.minusDays(9), today.minusDays(1)).subtract(dueBefore))
        .isEqualByComparingTo("1800.00");

    // The database: the schedule covers what is owed; terms never change.
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
    assertRefused(
        "terms cannot change",
        "UPDATE loan_installments SET due_date = due_date + 1 WHERE loan_id ="
            + " (SELECT id FROM loan_accounts WHERE loan_number = ?)",
        no);
    assertRefused(
        "is superseded and cannot change",
        "UPDATE loan_installments SET superseded_by_version_id = NULL, status = 'PENDING'"
            + " WHERE superseded_by_version_id IS NOT NULL AND loan_id ="
            + " (SELECT id FROM loan_accounts WHERE loan_number = ?)",
        no);
    assertRefused(
        "newer version of its loan",
        "UPDATE loan_installments i SET superseded_by_version_id = i.schedule_version_id,"
            + " status = 'SUPERSEDED' WHERE i.superseded_by_version_id IS NULL AND i.loan_id ="
            + " (SELECT id FROM loan_accounts WHERE loan_number = ?)",
        no);
    assertRefused(
        "newest schedule version",
        "INSERT INTO loan_installments (loan_id, schedule_version_id, seq, due_date,"
            + " expected_amount) SELECT v.loan_id, v.id, 999, current_date, 1"
            + " FROM loan_schedule_versions v JOIN loan_accounts l ON l.id = v.loan_id"
            + " WHERE l.loan_number = ? AND v.version_no = 1",
        no);
    jdbc.execute("SAVEPOINT covers");
    jdbc.update(
        "INSERT INTO loan_schedule_versions (loan_id, version_no, reason, effective_date,"
            + " installment_amount, installment_count, segment_total)"
            + " SELECT id, 3, 'RESCHEDULE', current_date, 1, 1, 1 FROM loan_accounts"
            + " WHERE loan_number = ?",
        no);
    assertRefused(
        "schedule covers",
        "UPDATE loan_installments i SET superseded_by_version_id = v.id, status = 'SUPERSEDED'"
            + " FROM loan_schedule_versions v WHERE v.loan_id = i.loan_id AND v.version_no = 3"
            + " AND i.superseded_by_version_id IS NULL AND i.seq = 160 AND i.loan_id ="
            + " (SELECT id FROM loan_accounts WHERE loan_number = ?)",
        no);
    jdbc.execute("ROLLBACK TO SAVEPOINT covers");
  }

  @Test
  void weeklyLoansRescheduleMonthlyLoansDoNot() throws Exception {
    Map<String, Object> weekly = new LinkedHashMap<>();
    weekly.put("customerId", customer("Om Prakash").getPublicId().toString());
    weekly.put("principal", "10000.00");
    weekly.put("inputMode", "TOTAL");
    weekly.put("totalPayable", "12000.00");
    weekly.put("installmentCount", 12);
    weekly.put("firstDueDate", today.plusDays(7).toString());
    weekly.put("disbursementMethod", "CASH");
    String no = create("weekly", weekly);

    Map<String, Object> terms = new LinkedHashMap<>();
    terms.put("installmentAmount", "500.00");
    terms.put("reason", "Smaller weekly amount agreed with the customer");
    JsonNode done =
        body(reschedule(admin, no, terms, UUID.randomUUID()).andExpect(status().isOk()))
            .get("data");
    assertThat(done.at("/terms/segmentInstallments").asInt()).isEqualTo(24);
    assertThat(done.at("/terms/firstDueDate").asText()).isEqualTo(today.plusDays(7).toString());
    assertThat(done.at("/terms/newExpectedEndDate").asText())
        .isEqualTo(today.plusDays(7).plusWeeks(23).toString());
    assertThat(done.at("/loan/balances/totalOutstanding").asText()).isEqualTo("12000.00");

    // Nothing left after the effective date: refused.
    terms.put("effectiveDate", today.plusDays(7).plusWeeks(23).toString());
    reschedule(admin, no, terms, UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("NOTHING_TO_RESCHEDULE"));
    terms.put("effectiveDate", today.minusDays(1).toString());
    reschedule(admin, no, terms, UUID.randomUUID())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("effectiveDate"));

    Map<String, Object> monthly = new LinkedHashMap<>();
    monthly.put("customerId", customer("Kavita Joshi").getPublicId().toString());
    monthly.put("principal", "10000.00");
    monthly.put("pricingModel", "FIXED_TOTAL");
    monthly.put("totalPayable", "12000.00");
    monthly.put("disbursementMethod", "CASH");
    String m = create("monthly", monthly);
    preview(admin, m, Map.of())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("RESCHEDULE_NOT_SUPPORTED"));

    // Collectors may not reschedule, even their own customers' daily loans.
    String d = create("daily", daily(customer("Arun Singh")));
    preview(mine, d, Map.of()).andExpect(status().isForbidden());
    reschedule(mine, d, Map.of("reason", "Trying from the field"), UUID.randomUUID())
        .andExpect(status().isForbidden());
    preview(admin, "DL-1999-99999", Map.of()).andExpect(status().isNotFound());
  }

  // ------------------------------------------------------------------ holiday

  @Test
  void aHolidayMovesTheOpenInstallmentsOnItOnce() throws Exception {
    LocalDate h = today.plusDays(5);
    String a = create("daily", daily(customer("Meena Kumari"))); // seq 5 due on h
    String paidAhead = create("daily", daily(customer("Suresh Pal")));
    pay(paidAhead, "1000.00"); // seq 1..5 paid: nothing to move

    Map<String, Object> weekly = new LinkedHashMap<>();
    weekly.put("customerId", customer("Raju Saini").getPublicId().toString());
    weekly.put("principal", "10000.00");
    weekly.put("inputMode", "TOTAL");
    weekly.put("totalPayable", "12000.00");
    weekly.put("installmentCount", 12);
    weekly.put("firstDueDate", h.toString());
    weekly.put("disbursementMethod", "CASH");
    String w = create("weekly", weekly);

    Map<String, Object> monthly = new LinkedHashMap<>();
    monthly.put("customerId", customer("Pooja Rani").getPublicId().toString());
    monthly.put("principal", "10000.00");
    monthly.put("pricingModel", "FIXED_TOTAL");
    monthly.put("totalPayable", "12000.00");
    monthly.put("termDays", 5);
    monthly.put("disbursementMethod", "CASH");
    String m = create("monthly", monthly);
    String endA = loan(a).get("expectedEndDate").asText();

    String id =
        body(call(postJson(
                        "/api/v1/holidays",
                        toJson(Map.of("date", h.toString(), "name", "Local fair")))
                    .bearer(admin))
                .andExpect(status().isCreated()))
            .at("/data/publicId")
            .asText();
    // Adding the holiday changed nothing (D-51).
    assertThat(loan(a).get("expectedEndDate").asText()).isEqualTo(endA);

    List<String> mineLoans = List.of(a, paidAhead, w, m);
    JsonNode preview =
        body(call(postJson("/api/v1/holidays/" + id + "/reschedule-preview", "{}").bearer(admin))
                .andExpect(status().isOk()))
            .get("data");
    List<JsonNode> rows = mineOnly(preview, mineLoans);
    assertThat(rows).extracting(r -> r.get("loanNumber").asText()).containsExactly(a, m, w);
    assertThat(rows).extracting(r -> r.get("status").asText()).containsOnly("READY");
    assertThat(rows.get(0).get("moves")).hasSize(116);
    assertThat(rows.get(0).at("/moves/0/newDate").asText()).isEqualTo(h.plusDays(1).toString());
    assertThat(rows.get(0).get("newExpectedEndDate").asText())
        .isEqualTo(LocalDate.parse(endA).plusDays(1).toString());
    assertThat(rows.get(1).get("moves")).hasSize(1);
    assertThat(rows.get(1).get("newExpectedEndDate").asText()).isEqualTo(h.plusDays(1).toString());
    assertThat(rows.get(2).get("moves")).hasSize(1);
    assertThat(rows.get(2).get("newExpectedEndDate").asText())
        .isEqualTo(h.plusWeeks(11).toString());

    // Collectors and other roles may not.
    call(postJson("/api/v1/holidays/" + id + "/reschedule-preview", "{}").bearer(mine))
        .andExpect(status().isForbidden());

    JsonNode applied =
        body(call(postJson("/api/v1/holidays/" + id + "/reschedule", toJson(Map.of("note", "Fair")))
                    .bearer(admin))
                .andExpect(status().isOk()))
            .get("data");
    rows = mineOnly(applied, mineLoans);
    assertThat(rows).extracting(r -> r.get("status").asText()).containsOnly("APPLIED");
    assertThat(rows).extracting(r -> r.get("scheduleVersion").asInt()).containsOnly(2);

    JsonNode live = installments(a, false);
    assertThat(live).hasSize(120);
    List<String> dueDates = new ArrayList<>();
    live.forEach(r -> dueDates.add(r.get("dueDate").asText()));
    assertThat(dueDates).doesNotContain(h.toString()).contains(h.plusDays(1).toString());
    assertThat(loan(a).get("expectedEndDate").asText())
        .isEqualTo(LocalDate.parse(endA).plusDays(1).toString());
    assertThat(loan(m).get("expectedEndDate").asText()).isEqualTo(h.plusDays(1).toString());
    assertThat(loan(paidAhead).get("expectedEndDate").asText()).isEqualTo(endA);
    assertThat(audits("LOAN_RESCHEDULED", a)).hasSize(1);
    assertThat(audits("HOLIDAY_RESCHEDULE_APPLIED", id)).hasSize(1);
    assertThat(
            jdbc.queryForObject(
                "SELECT reason FROM loan_schedule_versions v JOIN loan_accounts l"
                    + " ON l.id = v.loan_id WHERE l.loan_number = ? AND v.version_no = 2",
                String.class,
                w))
        .isEqualTo("HOLIDAY_RESCHEDULE");

    // A second run moves nothing.
    JsonNode again =
        body(call(postJson("/api/v1/holidays/" + id + "/reschedule", "{}").bearer(admin))
                .andExpect(status().isOk()))
            .get("data");
    assertThat(mineOnly(again, mineLoans)).isEmpty();
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");

    // Past holidays are history; unknown ones are 404.
    UUID past =
        jdbc.queryForObject(
            "INSERT INTO holidays (holiday_date, name) VALUES (?, 'Old') RETURNING public_id",
            UUID.class,
            today.minusDays(400));
    call(postJson("/api/v1/holidays/" + past + "/reschedule-preview", "{}").bearer(admin))
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("HOLIDAY_IN_PAST"));
    call(postJson("/api/v1/holidays/" + UUID.randomUUID() + "/reschedule-preview", "{}")
            .bearer(admin))
        .andExpect(status().isNotFound());
  }
}
