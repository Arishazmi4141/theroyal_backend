package com.theroyal.dashboard;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.customer.entity.Customer;
import com.theroyal.dashboard.service.LoanBook;
import com.theroyal.employee.entity.Employee;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.service.LoanQueryService;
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
 * Dashboards (A-01, E-01; spec §15). Production may hold real data, so every business-wide figure
 * is checked as the change caused by this test's own activity (after − before).
 *
 * <p>Scenario (T = today): capital ₹1,00,000 cash; expense ₹500 cash; daily loan ₹20,000 → ₹24,000
 * (₹200 × 120) disbursed in cash on T−10 (first due T−9); the collector collects ₹1,000 cash today,
 * which clears T−9..T−5 (FIFO) and is all principal (OD-4).
 */
class DashboardIT extends IntegrationTest {

  @Autowired Clock clock;
  @Autowired LoanBook book;
  @Autowired LoanQueryService loanQueries;
  @Autowired LoanAccountRepository loans;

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
    customer = createCustomer("Meena Kumari");
    assign(collector, customer);
    mine = tokenFor(users.findById(collector.getUser().getId()).orElseThrow(), PASSWORD);
  }

  // ------------------------------------------------------------------ helpers

  ResultActions postMoney(String token, String path, Map<String, Object> body) throws Exception {
    return call(
        post(path)
            .with(bearer(token))
            .header("Idempotency-Key", UUID.randomUUID().toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body)));
  }

  /** Runs the scenario and returns the loan number. */
  String scenario() throws Exception {
    postMoney(admin, "/api/v1/cash/capital-in", Map.of("amount", "100000.00", "account", "CASH"))
        .andExpect(status().isCreated());
    String category =
        body(call(get("/api/v1/expense-categories?status=ACTIVE").with(bearer(admin))))
            .at("/data/0/id")
            .asText();
    postMoney(
            admin,
            "/api/v1/expenses",
            Map.of("categoryId", category, "amount", "500.00", "paidFrom", "CASH"))
        .andExpect(status().isCreated());
    Map<String, Object> loan = new LinkedHashMap<>();
    loan.put("customerId", customer.getPublicId().toString());
    loan.put("principal", "20000.00");
    loan.put("inputMode", "TOTAL");
    loan.put("totalPayable", "24000.00");
    loan.put("installmentCount", 120);
    loan.put("disbursementMethod", "CASH");
    loan.put("disbursementDate", today.minusDays(10).toString());
    loan.put("acknowledgedWarnings", List.of("BACKDATED_DISBURSEMENT"));
    String loanNo =
        body(postMoney(admin, "/api/v1/loans/daily", loan).andExpect(status().isCreated()))
            .at("/data/loanNumber")
            .asText();
    postMoney(
            mine,
            "/api/v1/collections",
            Map.of("loanNumber", loanNo, "amount", "1000.00", "method", "CASH"))
        .andExpect(status().isCreated());
    em.clear();
    return loanNo;
  }

  JsonNode summary(String query) throws Exception {
    return body(call(get("/api/v1/dashboard/admin/summary" + query).with(bearer(admin)))
            .andExpect(status().isOk()))
        .get("data");
  }

  JsonNode chart(String chart, String query) throws Exception {
    return body(call(get("/api/v1/dashboard/admin/charts/" + chart + query).with(bearer(admin)))
            .andExpect(status().isOk()))
        .get("data");
  }

  static BigDecimal delta(JsonNode after, JsonNode before, String path) {
    return new BigDecimal(after.at(path).asText())
        .subtract(new BigDecimal(before.at(path).asText()));
  }

  static int countDelta(JsonNode after, JsonNode before, String path) {
    return after.at(path).asInt() - before.at(path).asInt();
  }

  /** The bucket starting on {@code day}. */
  static JsonNode bucket(JsonNode chart, LocalDate day) {
    for (JsonNode b : chart.get("buckets")) {
      if (b.get("start").asText().equals(day.toString())) {
        return b;
      }
    }
    throw new AssertionError("no bucket for " + day);
  }

  // ------------------------------------------------------------------ tests

  @Test
  void adminSummaryFollowsTheSpecDefinitions() throws Exception {
    String period = "?from=" + today.minusDays(30) + "&to=" + today;
    JsonNode before = summary(period);
    JsonNode weeklyBefore = summary(period + "&loanType=weekly");
    String loanNo = scenario();
    JsonNode after = summary(period);

    assertThat(after.get("asOf").asText()).isEqualTo(today.toString());
    assertThat(after.get("from").asText()).isEqualTo(today.minusDays(30).toString());
    assertThat(after.get("loanType").isNull()).isTrue();

    // Business (always business-wide).
    assertThat(delta(after, before, "/business/capitalInvested")).isEqualByComparingTo("100000");
    assertThat(delta(after, before, "/business/cashInBusiness"))
        .isEqualByComparingTo("79500"); // + 1,00,000 − 500 − 20,000
    assertThat(delta(after, before, "/business/cashWithEmployees")).isEqualByComparingTo("1000");
    assertThat(delta(after, before, "/business/bank")).isEqualByComparingTo("0");

    // Loan book, live.
    assertThat(delta(after, before, "/position/principalOutstanding"))
        .isEqualByComparingTo("19000");
    assertThat(delta(after, before, "/position/expectedReceivables")).isEqualByComparingTo("23000");
    assertThat(delta(after, before, "/position/contractInterestOutstanding"))
        .isEqualByComparingTo("4000");
    assertThat(delta(after, before, "/position/arrears"))
        .isEqualByComparingTo("800"); // 9 × 200 due before today − 1,000
    assertThat(delta(after, before, "/position/overdueAmount"))
        .isEqualByComparingTo("200"); // T−9..T−4 beyond 3 grace days: 1,200 − 1,000
    assertThat(countDelta(after, before, "/position/activeLoans")).isEqualTo(1);
    assertThat(countDelta(after, before, "/position/inArrearsLoans")).isEqualTo(1);
    assertThat(countDelta(after, before, "/position/activeCustomers")).isEqualTo(1);

    // Today.
    assertThat(delta(after, before, "/today/due")).isEqualByComparingTo("200");
    assertThat(delta(after, before, "/today/collected")).isEqualByComparingTo("1000");
    assertThat(delta(after, before, "/today/remaining")).isEqualByComparingTo("1000");
    assertThat(delta(after, before, "/today/overdue")).isEqualByComparingTo("200");
    assertThat(countDelta(after, before, "/today/loansDue")).isEqualTo(1);
    assertThat(countDelta(after, before, "/today/receipts")).isEqualTo(1);

    // Period: cash received = principal recovered + interest earned.
    assertThat(delta(after, before, "/period/moneyDisbursed")).isEqualByComparingTo("20000");
    assertThat(delta(after, before, "/period/grossNewLending")).isEqualByComparingTo("20000");
    assertThat(delta(after, before, "/period/cashReceived")).isEqualByComparingTo("1000");
    assertThat(delta(after, before, "/period/principalRecovered")).isEqualByComparingTo("1000");
    assertThat(delta(after, before, "/period/interestEarned")).isEqualByComparingTo("0");
    assertThat(delta(after, before, "/period/expenses")).isEqualByComparingTo("500");
    assertThat(delta(after, before, "/period/realizedProfit")).isEqualByComparingTo("-500");
    assertThat(delta(after, before, "/period/dueInPeriod")).isEqualByComparingTo("2000");
    assertThat(delta(after, before, "/period/collectedOnDue")).isEqualByComparingTo("1000");
    assertThat(after.at("/period/cashReceived").asText())
        .isEqualTo(
            new BigDecimal(after.at("/period/principalRecovered").asText())
                .add(new BigDecimal(after.at("/period/interestEarned").asText()))
                .toPlainString());

    // Estimate: the loan is in arrears, so its interest is at risk, not estimated profit.
    assertThat(delta(after, before, "/estimate/realizedProfitToDate")).isEqualByComparingTo("-500");
    assertThat(delta(after, before, "/estimate/atRiskInterest")).isEqualByComparingTo("4000");
    assertThat(delta(after, before, "/estimate/contractInterestCurrent")).isEqualByComparingTo("0");
    assertThat(countDelta(after, before, "/estimate/atRiskLoans")).isEqualTo(1);

    // Top overdue: arrears ₹800, overdue ₹200, oldest unpaid T−4.
    JsonNode top = null;
    for (JsonNode l : after.get("topOverdue")) {
      if (l.get("loanNumber").asText().equals(loanNo)) {
        top = l;
      }
    }
    if (top != null) { // listed unless production already has ten loans more overdue
      assertThat(top.get("arrears").asText()).isEqualTo("800.00");
      assertThat(top.get("overdue").asText()).isEqualTo("200.00");
      assertThat(top.get("daysPastDue").asInt()).isEqualTo(4);
      assertThat(top.get("delinquency").asText()).isEqualTo("IN_ARREARS");
      assertThat(top.get("collectorName").asText()).isEqualTo(collector.getFullName());
    }

    // The SQL delinquency agrees with the Java position calculator.
    assertThat(book.delinquency(loanNo, today))
        .isEqualTo(
            loanQueries
                .position(loans.findByLoanNumber(loanNo).orElseThrow(), today)
                .delinquency()
                .name());

    // Loan type filter: a daily loan changes nothing for WEEKLY, except business-wide expenses.
    JsonNode weekly = summary(period + "&loanType=weekly");
    assertThat(weekly.get("loanType").asText()).isEqualTo("WEEKLY");
    assertThat(delta(weekly, weeklyBefore, "/position/principalOutstanding"))
        .isEqualByComparingTo("0");
    assertThat(delta(weekly, weeklyBefore, "/period/cashReceived")).isEqualByComparingTo("0");
    assertThat(delta(weekly, weeklyBefore, "/period/expenses")).isEqualByComparingTo("500");
    assertThat(weekly.at("/period/realizedProfit").isNull()).isTrue();
    assertThat(weekly.at("/estimate/estimatedProfit").isNull()).isTrue();
    assertThat(delta(weekly, weeklyBefore, "/business/capitalInvested"))
        .isEqualByComparingTo("100000");
  }

  @Test
  void chartsBucketTheSameFlows() throws Exception {
    String range = "?granularity=day&from=" + today.minusDays(10) + "&to=" + today;
    Map<String, JsonNode> before = new LinkedHashMap<>();
    for (String c : List.of("collections", "disbursements", "recovery", "outstanding", "profit")) {
      before.put(c, chart(c, range));
    }
    scenario();

    JsonNode collections = chart("collections", range);
    assertThat(collections.get("buckets")).hasSize(11);
    assertThat(collections.get("series").get(0).asText()).isEqualTo("CASH");
    JsonNode t = bucket(collections, today);
    JsonNode t0 = bucket(before.get("collections"), today);
    assertThat(delta(t, t0, "/values/CASH")).isEqualByComparingTo("1000");
    assertThat(delta(t, t0, "/values/total")).isEqualByComparingTo("1000");
    assertThat(t.get("count").asLong() - t0.get("count").asLong()).isEqualTo(1);

    JsonNode disbursed = bucket(chart("disbursements", range), today.minusDays(10));
    assertThat(
            delta(
                disbursed,
                bucket(before.get("disbursements"), today.minusDays(10)),
                "/values/disbursed"))
        .isEqualByComparingTo("20000");

    JsonNode recovery = bucket(chart("recovery", range), today);
    JsonNode recovery0 = bucket(before.get("recovery"), today);
    assertThat(delta(recovery, recovery0, "/values/cashReceived")).isEqualByComparingTo("1000");
    assertThat(delta(recovery, recovery0, "/values/principalRecovered"))
        .isEqualByComparingTo("1000");

    JsonNode outstanding = chart("outstanding", range);
    assertThat(
            delta(
                bucket(outstanding, today.minusDays(10)),
                bucket(before.get("outstanding"), today.minusDays(10)),
                "/values/principalOutstanding"))
        .isEqualByComparingTo("20000");
    assertThat(
            delta(
                bucket(outstanding, today),
                bucket(before.get("outstanding"), today),
                "/values/principalOutstanding"))
        .isEqualByComparingTo("19000");

    JsonNode profit = bucket(chart("profit", range), today);
    JsonNode profit0 = bucket(before.get("profit"), today);
    assertThat(delta(profit, profit0, "/values/expenses")).isEqualByComparingTo("500");
    assertThat(delta(profit, profit0, "/values/realizedProfit")).isEqualByComparingTo("-500");

    // Weekly buckets start on Monday; a month by year is one bucket.
    JsonNode weeks = chart("recovery", "?granularity=WEEK&from=" + today.minusDays(20));
    assertThat(LocalDate.parse(weeks.at("/buckets/1/start").asText()).getDayOfWeek().getValue())
        .isEqualTo(1);
    assertThat(chart("profit", "?granularity=year").get("buckets")).hasSize(1);
  }

  @Test
  void collectorPerformanceAndOwnDashboard() throws Exception {
    scenario();

    // Admin: the collector's day. Assigned today, so only today's installment is their target.
    JsonNode perf =
        body(call(get("/api/v1/employees/performance").with(bearer(admin)))
                .andExpect(status().isOk()))
            .get("data");
    JsonNode row = null;
    for (JsonNode r : perf.get("rows")) {
      if (r.get("employeeCode").asText().equals(collector.getEmployeeCode())) {
        row = r;
      }
    }
    assertThat(row).isNotNull();
    assertThat(row.get("target").asText()).isEqualTo("200.00");
    assertThat(row.get("collected").asText()).isEqualTo("1000.00");
    assertThat(row.get("efficiency").asText()).isEqualTo("500.0");
    assertThat(row.get("receipts").asInt()).isEqualTo(1);
    assertThat(row.get("assignedCustomers").asInt()).isEqualTo(1);
    assertThat(row.get("cashInHand").asText()).isEqualTo("1000.00");
    JsonNode viaChart = chart("employees", "?from=" + today + "&to=" + today);
    assertThat(viaChart.get("from").asText()).isEqualTo(today.toString());

    // The collector's own dashboard: same figures as Today's Collection.
    JsonNode me =
        body(call(get("/api/v1/dashboard/me/summary").with(bearer(mine)))
                .andExpect(status().isOk()))
            .get("data");
    assertThat(me.get("assignedCustomers").asInt()).isEqualTo(1);
    assertThat(me.get("activeLoans").asInt()).isEqualTo(1);
    assertThat(me.at("/today/target").asText()).isEqualTo("2000.00"); // 9 days + today
    assertThat(me.at("/today/collected").asText()).isEqualTo("1000.00");
    assertThat(me.at("/today/collectedPercent").asText()).isEqualTo("50.0");
    assertThat(me.at("/today/remaining").asText()).isEqualTo("1000.00");
    assertThat(me.at("/today/receipts").asInt()).isEqualTo(1);
    assertThat(me.at("/overdue/loans").asInt()).isEqualTo(1);
    assertThat(me.at("/overdue/amount").asText()).isEqualTo("200.00");
    assertThat(me.at("/cash/tracked").asBoolean()).isTrue();
    assertThat(me.at("/cash/inHand").asText()).isEqualTo("1000.00");
    // Never business figures.
    assertThat(me.has("business")).isFalse();
    assertThat(me.has("period")).isFalse();

    JsonNode day =
        body(call(get("/api/v1/dashboard/me/charts/collections?granularity=day").with(bearer(mine)))
                .andExpect(status().isOk()))
            .get("data");
    assertThat(day.get("collected").asText()).isEqualTo("1000.00");
    assertThat(day.get("receipts").asInt()).isEqualTo(1);
    assertThat(day.at("/byMethod/CASH").asText()).isEqualTo("1000.00");
    assertThat(day.at("/byMethod/UPI").asText()).isEqualTo("0.00");
    assertThat(day.get("target").asText()).isEqualTo("200.00");
    assertThat(day.get("efficiency").asText()).isEqualTo("500.0");
    JsonNode month =
        body(call(
                get("/api/v1/dashboard/me/charts/collections?granularity=MONTH")
                    .with(bearer(mine))))
            .get("data");
    assertThat(month.get("from").asText()).isEqualTo(today.withDayOfMonth(1).toString());
    assertThat(month.get("buckets")).hasSize(today.getDayOfMonth());
    assertThat(month.get("collected").asText()).isEqualTo("1000.00");

    // An admin's own dashboard has no portfolio.
    call(get("/api/v1/dashboard/me/summary").with(bearer(admin)))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.assignedCustomers").value(0))
        .andExpect(jsonPath("$.data.today.target").value("0.00"));
  }

  @Test
  void accessAndValidation() throws Exception {
    call(get("/api/v1/dashboard/admin/summary").with(bearer(mine)))
        .andExpect(status().isForbidden());
    call(get("/api/v1/dashboard/admin/charts/collections").with(bearer(mine)))
        .andExpect(status().isForbidden());
    call(get("/api/v1/employees/performance").with(bearer(mine))).andExpect(status().isForbidden());
    call(get("/api/v1/dashboard/admin/summary?to=" + today.plusDays(1)).with(bearer(admin)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("to"));
    call(get("/api/v1/dashboard/admin/charts/pie").with(bearer(admin)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("chart"));
    call(get("/api/v1/dashboard/admin/summary?loanType=yearly").with(bearer(admin)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("loanType"));
    call(get("/api/v1/dashboard/admin/charts/collections?granularity=day&from="
                + today.minusYears(3))
            .with(bearer(admin)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("granularity"));
    call(get("/api/v1/dashboard/me/charts/collections?date=" + today.plusDays(1))
            .with(bearer(mine)))
        .andExpect(status().isBadRequest());
  }
}
