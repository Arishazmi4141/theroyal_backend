package com.theroyal.customer;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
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
 * The customer profile (A-04): totals across the customer's loans from the ledger and the live
 * position, missed installments across loans with their states, and the per-customer filters of
 * top-ups and renewals.
 */
class CustomerProfileIT extends IntegrationTest {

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

  ResultActions post(String path, Object body) throws Exception {
    return call(
        org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post(path)
            .with(bearer(admin))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body)));
  }

  /** Acknowledges every warning the preview raises (D-57), then creates the loan. */
  String create(String type, Map<String, Object> body) throws Exception {
    JsonNode preview =
        body(call(postJson("/api/v1/loans/" + type + "/preview", toJson(body)).bearer(admin))
                .andExpect(status().isOk()))
            .get("data");
    List<String> codes = new ArrayList<>();
    preview.get("warnings").forEach(w -> codes.add(w.get("code").asText()));
    Map<String, Object> confirmed = new LinkedHashMap<>(body);
    confirmed.put("acknowledgedWarnings", codes);
    return body(post("/api/v1/loans/" + type, confirmed).andExpect(status().isCreated()))
        .at("/data/loanNumber")
        .asText();
  }

  void pay(String loanNo, String amount, LocalDate on) throws Exception {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("loanNumber", loanNo);
    body.put("amount", amount);
    body.put("method", "CASH");
    body.put("paymentDate", on.toString());
    body.put("backdateReason", "Collected on the route, entered late");
    post("/api/v1/collections", body).andExpect(status().isCreated());
  }

  JsonNode summary(String id) throws Exception {
    return body(call(get("/api/v1/customers/" + id + "/summary").with(bearer(admin)))
            .andExpect(status().isOk()))
        .get("data");
  }

  ResultActions missed(String token, String id, String query) throws Exception {
    return call(
        get("/api/v1/customers/" + id + "/missed-installments" + query).with(bearer(token)));
  }

  JsonNode missed(String id, String query) throws Exception {
    return body(missed(admin, id, query).andExpect(status().isOk())).get("data");
  }

  @Test
  void theProfileTotalsAndMissedDaysCoverAllTheCustomersLoans() throws Exception {
    Customer c = createCustomer("Asha Devi");
    assign(collector, c);
    String id = c.getPublicId().toString();

    // A daily loan from five days ago: first due four days ago (₹200 a day).
    Map<String, Object> daily = new LinkedHashMap<>();
    daily.put("customerId", id);
    daily.put("principal", "20000.00");
    daily.put("inputMode", "TOTAL");
    daily.put("totalPayable", "24000.00");
    daily.put("installmentCount", 120);
    daily.put("disbursementMethod", "CASH");
    daily.put("disbursementDate", today.minusDays(5).toString());
    String a = create("daily", daily);
    pay(a, "200.00", today.minusDays(4)); // #1 on time
    pay(a, "100.00", today.minusDays(3)); // #2 half on time
    pay(a, "300.00", today.minusDays(1)); // #2 rest + #3 late; #4 (due yesterday) missed

    // A cancelled loan counts nowhere but in "cancelled".
    Map<String, Object> mistake = new LinkedHashMap<>(daily);
    mistake.remove("disbursementDate");
    String cancelled = create("daily", mistake);
    post("/api/v1/loans/" + cancelled + "/cancel", Map.of("reason", "Entered twice"))
        .andExpect(status().isOk());

    // A weekly loan paid out by UPI.
    Map<String, Object> weekly = new LinkedHashMap<>();
    weekly.put("customerId", id);
    weekly.put("principal", "10000.00");
    weekly.put("inputMode", "TOTAL");
    weekly.put("totalPayable", "12000.00");
    weekly.put("installmentCount", 12);
    weekly.put("firstDueDate", today.plusDays(7).toString());
    weekly.put("disbursementMethod", "UPI");
    create("weekly", weekly);

    JsonNode s = summary(id);
    assertThat(s.get("customerRef").asText()).isEqualTo(c.getCustomerRef());
    assertThat(s.get("status").asText()).isEqualTo("ACTIVE");
    assertThat(s.get("loanTypes").toString()).isEqualTo("[\"DAILY\",\"WEEKLY\",\"MONTHLY\"]");
    assertThat(s.at("/loans/total").asInt()).isEqualTo(3);
    assertThat(s.at("/loans/active").asInt()).isEqualTo(2);
    assertThat(s.at("/loans/cancelled").asInt()).isEqualTo(1);
    assertThat(s.at("/loans/closed").asInt()).isZero();
    assertThat(s.at("/loans/inArrears").asInt()).isZero();
    assertThat(s.get("principalLent").asText()).isEqualTo("30000.00");
    assertThat(s.get("moneyDisbursed").asText()).isEqualTo("30000.00");
    assertThat(s.get("cashCollected").asText()).isEqualTo("600.00");
    assertThat(s.get("principalRecovered").asText()).isEqualTo("600.00");
    assertThat(s.get("interestEarned").asText()).isEqualTo("0.00");
    assertThat(s.get("principalWrittenOff").asText()).isEqualTo("0.00");
    assertThat(s.get("outstanding").asText()).isEqualTo("35400.00");
    assertThat(s.get("principalOutstanding").asText()).isEqualTo("29400.00");
    assertThat(s.get("arrears").asText()).isEqualTo("200.00");
    assertThat(s.get("overdue").asText()).isEqualTo("0.00");
    assertThat(s.get("dueToday").asText()).isEqualTo("200.00");
    assertThat(s.at("/missed/ever").asInt()).isEqualTo(3);
    assertThat(s.at("/missed/open").asInt()).isEqualTo(1);
    assertThat(s.at("/missed/openAmount").asText()).isEqualTo("200.00");
    assertThat(s.get("lastPaymentDate").asText()).isEqualTo(today.minusDays(1).toString());

    // Missed days, latest first; cleared ones stay in the list (OD-2).
    JsonNode m = missed(id, "");
    assertThat(m).hasSize(3);
    JsonNode d4 = m.get(0);
    assertThat(d4.get("loanNumber").asText()).isEqualTo(a);
    assertThat(d4.get("seq").asInt()).isEqualTo(4);
    assertThat(d4.get("dueDate").asText()).isEqualTo(today.minusDays(1).toString());
    assertThat(d4.get("kind").asText()).isEqualTo("MISSED");
    assertThat(d4.get("state").asText()).isEqualTo("DUE");
    assertThat(d4.get("stillDue").asText()).isEqualTo("200.00");
    JsonNode d3 = m.get(1);
    assertThat(d3.get("kind").asText()).isEqualTo("MISSED");
    assertThat(d3.get("state").asText()).isEqualTo("CLEARED");
    assertThat(d3.get("paidLate").asText()).isEqualTo("200.00");
    assertThat(d3.get("clearedOn").asText()).isEqualTo(today.minusDays(1).toString());
    assertThat(d3.get("stillDue").asText()).isEqualTo("0.00");
    JsonNode d2 = m.get(2);
    assertThat(d2.get("seq").asInt()).isEqualTo(2);
    assertThat(d2.get("kind").asText()).isEqualTo("PARTIAL");
    assertThat(d2.get("receivedOnTime").asText()).isEqualTo("100.00");
    assertThat(d2.get("paidLate").asText()).isEqualTo("100.00");
    assertThat(d2.get("expected").asText()).isEqualTo("200.00");
    assertThat(missed(id, "?state=open")).hasSize(1);
    assertThat(missed(id, "?state=CLEARED")).hasSize(2);
    assertThat(missed(id, "?state=OVERDUE")).isEmpty();
    missed(admin, id, "?size=2&page=1")
        .andExpect(jsonPath("$.meta.totalElements").value(3))
        .andExpect(jsonPath("$.data[0].seq").value(2));
    missed(admin, id, "?state=LATE").andExpect(status().isBadRequest());

    // Folding the arrear into a reschedule: the day stays missed, its rest moved on.
    Map<String, Object> terms = new LinkedHashMap<>();
    terms.put("installmentAmount", "200.00");
    terms.put("foldArrears", true);
    JsonNode rp =
        body(call(postJson("/api/v1/loans/" + a + "/reschedule/preview", toJson(terms))
                    .bearer(admin))
                .andExpect(status().isOk()))
            .get("data");
    List<String> codes = new ArrayList<>();
    rp.get("warnings").forEach(w -> codes.add(w.get("code").asText()));
    terms.put("acknowledgedWarnings", codes);
    terms.put("reason", "Customer asked to restart the daily amount");
    post("/api/v1/loans/" + a + "/reschedule", terms).andExpect(status().isOk());
    JsonNode folded = missed(id, "");
    assertThat(folded).hasSize(3);
    assertThat(folded.get(0).get("state").asText()).isEqualTo("RESCHEDULED");
    assertThat(folded.get(0).get("stillDue").asText()).isEqualTo("0.00");
    JsonNode after = summary(id);
    assertThat(after.at("/missed/ever").asInt()).isEqualTo(3);
    assertThat(after.at("/missed/open").asInt()).isZero();
    assertThat(after.get("arrears").asText()).isEqualTo("0.00");
    assertThat(after.get("outstanding").asText()).isEqualTo("35400.00");

    // Top-ups and renewals of one customer.
    call(postJson(
                "/api/v1/loans/" + a + "/topups",
                toJson(Map.of("amount", "5000.00", "reason", "Stock for the season")))
            .bearer(admin))
        .andExpect(status().isCreated());
    call(get("/api/v1/topups?customerId=" + id).with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].loanNumber").value(a));
    call(get("/api/v1/topups?customerId=" + UUID.randomUUID()).with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(0));
    call(get("/api/v1/renewals?customerId=" + id).with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(0));

    // Another customer's profile is not affected; collectors may not read profiles.
    Customer other = createCustomer("Mohan Lal");
    JsonNode empty = summary(other.getPublicId().toString());
    assertThat(empty.at("/loans/total").asInt()).isZero();
    assertThat(empty.get("principalLent").asText()).isEqualTo("0.00");
    assertThat(empty.get("outstanding").asText()).isEqualTo("0.00");
    assertThat(empty.get("lastPaymentDate").isNull()).isTrue();
    assertThat(missed(other.getPublicId().toString(), "")).isEmpty();
    call(get("/api/v1/customers/" + id + "/summary").with(bearer(mine)))
        .andExpect(status().isForbidden());
    missed(mine, id, "").andExpect(status().isForbidden());
    call(get("/api/v1/customers/" + UUID.randomUUID() + "/summary").with(bearer(admin)))
        .andExpect(status().isNotFound());
  }

  @Test
  void aWrittenOffLoansUnpaidDaysEndWithIt() throws Exception {
    Customer c = createCustomer("Kavita Joshi");
    String id = c.getPublicId().toString();
    Map<String, Object> daily = new LinkedHashMap<>();
    daily.put("customerId", id);
    daily.put("principal", "20000.00");
    daily.put("inputMode", "TOTAL");
    daily.put("totalPayable", "24000.00");
    daily.put("installmentCount", 120);
    daily.put("disbursementMethod", "CASH");
    daily.put("disbursementDate", today.minusDays(3).toString());
    String a = create("daily", daily);
    post("/api/v1/loans/" + a + "/write-off", Map.of("reason", "Customer moved away"))
        .andExpect(status().isOk());

    JsonNode s = summary(id);
    assertThat(s.at("/loans/writtenOff").asInt()).isEqualTo(1);
    assertThat(s.at("/loans/active").asInt()).isZero();
    assertThat(s.get("principalWrittenOff").asText()).isEqualTo("20000.00");
    assertThat(s.get("outstanding").asText()).isEqualTo("0.00");
    assertThat(s.get("principalOutstanding").asText()).isEqualTo("0.00");
    assertThat(s.at("/missed/ever").asInt()).isEqualTo(2);
    assertThat(s.at("/missed/open").asInt()).isZero();
    JsonNode m = missed(id, "");
    assertThat(m).hasSize(2);
    assertThat(m.findValuesAsText("state")).containsOnly("ENDED");
    assertThat(m.findValuesAsText("stillDue")).containsOnly("0.00");
  }
}
