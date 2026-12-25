package com.theroyal.report;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.customer.entity.Customer;
import com.theroyal.employee.entity.Employee;
import com.theroyal.report.service.ReportService;
import com.theroyal.security.RateLimitedException;
import com.theroyal.security.RateLimiter;
import com.theroyal.support.IntegrationTest;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.Clock;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Reports and exports (A-25, A-26, E-09..E-12). Production may hold real data, so business-wide
 * figures are checked as the change caused by this test (after − before) or against the dashboard
 * for the same period; reports filtered on this test's new collector are checked exactly.
 *
 * <p>Scenario (T = today), as in DashboardIT: capital ₹1,00,000 cash; expense ₹500 cash; daily loan
 * ₹20,000 → ₹24,000 (₹200 × 120) disbursed in cash on T−10; the collector collects ₹1,000 cash
 * today (all principal, OD-4), clearing T−9..T−5.
 */
class ReportIT extends IntegrationTest {

  @Autowired Clock clock;
  @Autowired RateLimiter rateLimiter;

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
    customer = createCustomer("Kamla Devi");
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

  JsonNode fetch(String token, String path) throws Exception {
    return body(call(get(path).with(bearer(token))).andExpect(status().isOk()));
  }

  JsonNode report(String type, String query) throws Exception {
    return fetch(admin, "/api/v1/reports/" + type + query).get("data");
  }

  static BigDecimal money(JsonNode node, String path) {
    JsonNode v = node.at(path);
    return v.isMissingNode() || v.isNull() ? BigDecimal.ZERO : new BigDecimal(v.asText());
  }

  static BigDecimal delta(JsonNode after, JsonNode before, String path) {
    return money(after, path).subtract(money(before, path));
  }

  /** The row whose cell {@code key} equals {@code value}. */
  static JsonNode rowWith(JsonNode report, String key, String value) {
    for (JsonNode r : report.get("rows")) {
      if (r.at("/cells/" + key).asText().equals(value)) {
        return r.get("cells");
      }
    }
    throw new AssertionError("no row with " + key + " = " + value + " in " + report);
  }

  static List<String> columnKeys(JsonNode report) {
    List<String> keys = new ArrayList<>();
    report.get("columns").forEach(c -> keys.add(c.get("key").asText()));
    return keys;
  }

  MvcResult export(String token, String path) throws Exception {
    return call(get(path).with(bearer(token))).andReturn();
  }

  int exportAudits(long userId) {
    Integer n =
        jdbc.queryForObject(
            "SELECT count(*) FROM audit_logs WHERE action = 'EXPORT_GENERATED'"
                + " AND actor_user_id = ?",
            Integer.class,
            userId);
    return n == null ? 0 : n;
  }

  // ------------------------------------------------------------------ tests

  @Test
  void collectionsCashFlowAndProfitAgreeWithTheLedgerAndTheDashboard() throws Exception {
    String period = "?from=" + today.minusDays(10) + "&to=" + today;
    String todayOnly = "?from=" + today + "&to=" + today;
    JsonNode collBefore = report("collections", todayOnly);
    JsonNode flowBefore = report("cash-flow", period);
    JsonNode collectorsBefore = report("cash-flow", period + "&account=collectors");
    JsonNode disbBefore = report("disbursements", period);
    JsonNode plBefore = report("profit-loss", period + "&compare=true");
    String loanNo = scenario();

    // Collections: one receipt today, in cash, all net.
    JsonNode coll = report("collections", todayOnly);
    assertThat(coll.get("title").asText()).isEqualTo("Daily collections");
    assertThat(columnKeys(coll))
        .containsExactly(
            "from", "receipts", "cash", "upi", "bank", "other", "gross", "reversed", "net");
    assertThat(coll.get("rows")).hasSize(1);
    assertThat(delta(coll, collBefore, "/totals/cells/net")).isEqualByComparingTo("1000");
    assertThat(delta(coll, collBefore, "/totals/cells/cash")).isEqualByComparingTo("1000");
    assertThat(
            coll.at("/totals/cells/receipts").asInt()
                - collBefore.at("/totals/cells/receipts").asInt())
        .isEqualTo(1);
    JsonNode byCollector =
        report("collections", todayOnly + "&employeeId=" + collector.getPublicId());
    assertThat(byCollector.at("/totals/cells/net").asText()).isEqualTo("1000.00");
    assertThat(byCollector.at("/filters/1/label").asText()).isEqualTo("Collector");
    JsonNode weekly = report("collections", period + "&granularity=week&loanType=daily");
    assertThat(weekly.get("title").asText()).isEqualTo("Weekly collections");
    assertThat(columnKeys(weekly)).startsWith("from", "to", "receipts");
    assertThat(weekly.at("/rows/0/cells/from").asText()).isEqualTo(today.minusDays(10).toString());

    // The same period on the dashboard: identical totals, whatever else production holds.
    JsonNode dash =
        fetch(admin, "/api/v1/dashboard/admin/summary" + period).get("data").get("period");
    JsonNode collPeriod = report("collections", period);
    assertThat(money(collPeriod, "/totals/cells/net"))
        .isEqualByComparingTo(dash.get("cashReceived").asText());

    // Cash flow: the scenario's movements, and every row foots.
    JsonNode flow = report("cash-flow", period);
    assertThat(delta(flow, flowBefore, "/totals/cells/capital")).isEqualByComparingTo("100000");
    assertThat(delta(flow, flowBefore, "/totals/cells/disbursements"))
        .isEqualByComparingTo("20000");
    assertThat(delta(flow, flowBefore, "/totals/cells/expenses")).isEqualByComparingTo("500");
    assertThat(delta(flow, flowBefore, "/totals/cells/collections")).isEqualByComparingTo("1000");
    assertThat(delta(flow, flowBefore, "/totals/cells/closing")).isEqualByComparingTo("80500");
    assertThat(money(flow, "/totals/cells/disbursements"))
        .isEqualByComparingTo(dash.get("moneyDisbursed").asText());
    BigDecimal previousClosing = money(flow, "/totals/cells/opening");
    for (JsonNode r : flow.get("rows")) {
      JsonNode c = r.get("cells");
      assertThat(money(c, "/opening")).isEqualByComparingTo(previousClosing);
      BigDecimal expected =
          money(c, "/opening")
              .add(money(c, "/collections"))
              .add(money(c, "/capital"))
              .subtract(money(c, "/disbursements"))
              .subtract(money(c, "/expenses"))
              .subtract(money(c, "/drawings"))
              .add(money(c, "/transfers"))
              .add(money(c, "/other"));
      assertThat(money(c, "/closing")).isEqualByComparingTo(expected);
      previousClosing = money(c, "/closing");
    }
    assertThat(money(flow, "/totals/cells/closing")).isEqualByComparingTo(previousClosing);
    JsonNode tenDaysAgo = rowWith(flow, "from", today.minusDays(10).toString());
    assertThat(money(tenDaysAgo, "/disbursements")).isGreaterThanOrEqualTo(new BigDecimal("20000"));
    JsonNode collectors = report("cash-flow", period + "&account=collectors");
    assertThat(delta(collectors, collectorsBefore, "/totals/cells/collections"))
        .isEqualByComparingTo("1000");
    assertThat(delta(collectors, collectorsBefore, "/totals/cells/capital"))
        .isEqualByComparingTo("0");

    // Disbursements: the new loan, and the same total as the ledger.
    JsonNode disb = report("disbursements", period);
    JsonNode lent = rowWith(disb, "loan", loanNo);
    assertThat(lent.get("kind").asText()).isEqualTo("New loan");
    assertThat(lent.get("date").asText()).isEqualTo(today.minusDays(10).toString());
    assertThat(lent.get("principal").asText()).isEqualTo("20000.00");
    assertThat(lent.get("netCash").asText()).isEqualTo("20000.00");
    assertThat(lent.get("method").asText()).isEqualTo("Cash");
    assertThat(delta(disb, disbBefore, "/totals/cells/netCash")).isEqualByComparingTo("20000");
    assertThat(money(disb, "/totals/cells/netCash"))
        .isEqualByComparingTo(dash.get("moneyDisbursed").asText());
    assertThat(money(disb, "/totals/cells/principal"))
        .isEqualByComparingTo(dash.get("grossNewLending").asText());

    // Profit and loss: the expense lowers profit; the collection is principal, not income.
    JsonNode pl = report("profit-loss", period + "&compare=true");
    assertThat(pl.get("sortable").asBoolean()).isFalse();
    assertThat(columnKeys(pl)).containsExactly("item", "current", "previous", "change");
    assertThat(pl.get("totals").isNull()).isTrue();
    assertThat(
            delta(
                rowWith(pl, "item", "Total expenses"),
                rowWith(plBefore, "item", "Total expenses"),
                "/current"))
        .isEqualByComparingTo("500");
    assertThat(
            delta(
                rowWith(pl, "item", "Interest income (cash)"),
                rowWith(plBefore, "item", "Interest income (cash)"),
                "/current"))
        .isEqualByComparingTo("0");
    JsonNode net = rowWith(pl, "item", "Net realised profit");
    assertThat(money(net, "/current")).isEqualByComparingTo(dash.get("realizedProfit").asText());
    assertThat(money(net, "/change"))
        .isEqualByComparingTo(money(net, "/current").subtract(money(net, "/previous")));
    assertThat(pl.at("/rows/0/style").asText()).isEqualTo("SECTION");
    assertThat(pl.at("/summary/0/label").asText()).isEqualTo("Net realised profit");
    assertThat(money(pl, "/summary/0/value")).isEqualByComparingTo(money(net, "/current"));
    // The statement foots: income − expenses = net.
    assertThat(
            money(rowWith(pl, "item", "Total income"), "/current")
                .subtract(money(rowWith(pl, "item", "Total expenses"), "/current")))
        .isEqualByComparingTo(money(net, "/current"));
    // Contribution by type: the daily loan earned nothing yet, so no change for any type.
    for (String type : List.of("Daily", "Weekly", "Monthly")) {
      assertThat(delta(rowWith(pl, "item", type), rowWith(plBefore, "item", type), "/current"))
          .isEqualByComparingTo("0");
    }
    call(get("/api/v1/reports/profit-loss" + period + "&sort=current").with(bearer(admin)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("sort"));
  }

  @Test
  void loanReportsShowTheLivePositionAndCollectorFigures() throws Exception {
    String loanNo = scenario();
    String byCollector = "?employeeId=" + collector.getPublicId();

    JsonNode active = report("active-loans", byCollector);
    assertThat(active.get("from").isNull()).isTrue();
    assertThat(active.get("to").asText()).isEqualTo(today.toString());
    assertThat(active.get("rows")).hasSize(1);
    JsonNode a = rowWith(active, "loan", loanNo);
    assertThat(a.get("type").asText()).isEqualTo("Daily");
    assertThat(a.get("customer").asText()).isEqualTo(customer.getFullName());
    assertThat(a.get("collector").asText()).isEqualTo(collector.getFullName());
    assertThat(a.get("disbursedOn").asText()).isEqualTo(today.minusDays(10).toString());
    assertThat(a.get("principal").asText()).isEqualTo("20000.00");
    assertThat(a.get("totalPayable").asText()).isEqualTo("24000.00");
    assertThat(a.get("collected").asText()).isEqualTo("1000.00");
    assertThat(a.get("outstanding").asText()).isEqualTo("23000.00");
    assertThat(a.get("arrears").asText()).isEqualTo("800.00");
    assertThat(a.get("delinquency").asText()).isEqualTo("In arrears");
    assertThat(a.get("contractEnd").asText()).isNotBlank();
    assertThat(active.at("/totals/cells/outstanding").asText()).isEqualTo("23000.00");
    assertThat(report("active-loans", byCollector + "&delinquency=current").get("rows")).isEmpty();
    assertThat(report("active-loans", byCollector + "&loanType=weekly").get("rows")).isEmpty();

    JsonNode overdue = report("overdue-loans", byCollector);
    JsonNode o = rowWith(overdue, "loan", loanNo);
    assertThat(o.get("arrears").asText()).isEqualTo("800.00");
    assertThat(o.get("overdue").asText()).isEqualTo("200.00");
    assertThat(o.get("oldestUnpaid").asText()).isEqualTo(today.minusDays(4).toString());
    assertThat(o.get("dpd").asInt()).isEqualTo(4);
    assertThat(o.get("lastPayment").asText()).isEqualTo(today.toString());

    JsonNode outstanding = report("customer-outstanding", byCollector);
    assertThat(outstanding.get("rows")).hasSize(1);
    JsonNode c = outstanding.at("/rows/0/cells");
    assertThat(c.get("customer").asText()).isEqualTo(customer.getFullName());
    assertThat(c.get("loans").asInt()).isEqualTo(1);
    assertThat(c.get("outstanding").asText()).isEqualTo("23000.00");
    assertThat(c.get("arrears").asText()).isEqualTo("800.00");
    assertThat(c.get("overdue").asText()).isEqualTo("200.00");
    assertThat(c.get("maxDpd").asInt()).isEqualTo(4);
    assertThat(c.has("mobile")).as("no mobile numbers in reports").isFalse();

    // Collector against target: due today ₹200, collected ₹1,000; then a ₹400 handover.
    Map<String, Object> handover = new LinkedHashMap<>();
    handover.put("employeeId", collector.getPublicId().toString());
    handover.put("amount", "400.00");
    handover.put("differenceReason", "Rest tomorrow");
    handover.put("acknowledgedWarnings", List.of("HANDOVER_SHORTAGE"));
    postMoney(admin, "/api/v1/cash/handovers", handover).andExpect(status().isCreated());
    JsonNode perf = report("employee-collections", "?from=" + today + "&to=" + today);
    JsonNode e = rowWith(perf, "code", collector.getEmployeeCode());
    assertThat(e.get("target").asText()).isEqualTo("200.00");
    assertThat(e.get("collected").asText()).isEqualTo("1000.00");
    assertThat(e.get("efficiency").asText()).isEqualTo("500.0");
    assertThat(e.get("receipts").asInt()).isEqualTo(1);
    assertThat(e.get("handedOver").asText()).isEqualTo("400.00");
    assertThat(e.get("inHand").asText()).isEqualTo("600.00");
    assertThat(e.get("customers").asInt()).isEqualTo(1);

    // Event reports run (production may have none of these yet).
    JsonNode closed = report("closed-loans", "?status=renewed");
    assertThat(closed.at("/filters/0/value").asText()).isEqualTo("Renewed");
    assertThat(report("renewals", "?loanType=daily").get("columns")).isNotEmpty();
    assertThat(report("topups", "?status=disbursed").get("columns")).isNotEmpty();

    // Sorting and paging over the whole report; totals cover every row.
    JsonNode page = report("active-loans", "?size=1&sort=outstanding,desc");
    assertThat(page.get("rows")).hasSize(1);
    JsonNode meta =
        body(call(get("/api/v1/reports/active-loans?size=1").with(bearer(admin)))).get("meta");
    assertThat(meta.get("size").asInt()).isEqualTo(1);
    assertThat(meta.get("totalElements").asInt()).isGreaterThanOrEqualTo(1);
  }

  @Test
  void ownReportsExportsAccessAndLimits() throws Exception {
    String loanNo = scenario();
    long collectorUser = collector.getUser().getId();

    JsonNode day = fetch(mine, "/api/v1/me/reports/collections").get("data");
    assertThat(day.get("title").asText()).isEqualTo("My daily collections");
    assertThat(day.get("rows")).hasSize(1);
    JsonNode receipt = day.at("/rows/0/cells");
    assertThat(receipt.get("loan").asText()).isEqualTo(loanNo);
    assertThat(receipt.get("amount").asText()).isEqualTo("1000.00");
    assertThat(receipt.get("method").asText()).isEqualTo("Cash");
    assertThat(receipt.get("status").asText()).isEqualTo("Posted");
    // Timestamps are UTC in JSON like every other API timestamp; files print them in IST.
    assertThat(java.time.OffsetDateTime.parse(receipt.get("recordedAt").asText()).toLocalDate())
        .isBetween(today.minusDays(1), today);
    assertThat(day.at("/summary/0/value").asText()).isEqualTo("1000.00");
    assertThat(day.at("/summary/2/label").asText()).isEqualTo("Target");
    assertThat(day.at("/summary/2/value").asText()).isEqualTo("200.00");
    assertThat(day.at("/summary/3/value").asText()).isEqualTo("500.0");
    JsonNode year = fetch(mine, "/api/v1/me/reports/collections?granularity=year").get("data");
    assertThat(year.get("rows")).hasSize(today.getMonthValue());
    assertThat(year.at("/totals/cells/net").asText()).isEqualTo("1000.00");
    assertThat(
            fetch(mine, "/api/v1/me/reports/collections?granularity=week")
                .at("/data/totals/cells/net")
                .asText())
        .isEqualTo("1000.00");

    // Collector PDF of their own day: a file, attached, audited.
    MvcResult pdf = export(mine, "/api/v1/me/reports/collections/export?format=pdf");
    assertThat(pdf.getResponse().getStatus()).isEqualTo(200);
    // server.servlet.encoding.force adds ";charset=UTF-8" to every response (known issue).
    assertThat(MediaType.parseMediaType(pdf.getResponse().getContentType()).getSubtype())
        .isEqualTo("pdf");
    assertThat(pdf.getResponse().getHeader("Content-Disposition"))
        .isEqualTo("attachment; filename=\"my-collections_" + today + ".pdf\"");
    assertThat(pdf.getResponse().getHeader("Cache-Control")).isEqualTo("no-store");
    String text = ReportFixtures.pdfText(pdf.getResponse().getContentAsByteArray());
    assertThat(text).contains("My daily collections").contains(loanNo).contains("₹1,000.00");
    assertThat(exportAudits(collectorUser)).isEqualTo(1);
    Map<String, Object> audit =
        jdbc.queryForMap(
            "SELECT entity_type, entity_id, after_data->>'format' AS format,"
                + " after_data->>'rows' AS row_count FROM audit_logs"
                + " WHERE action = 'EXPORT_GENERATED' AND actor_user_id = ?",
            collectorUser);
    assertThat(audit)
        .containsEntry("entity_type", "REPORT")
        .containsEntry("entity_id", "my-collections")
        .containsEntry("format", "PDF")
        .containsEntry("row_count", "1");

    // Admin Excel of active loans: typed cells with the loan.
    MvcResult xlsx =
        export(
            admin,
            "/api/v1/reports/active-loans/export?format=XLSX&employeeId="
                + collector.getPublicId());
    assertThat(xlsx.getResponse().getStatus()).isEqualTo(200);
    assertThat(MediaType.parseMediaType(xlsx.getResponse().getContentType()).getSubtype())
        .isEqualTo("vnd.openxmlformats-officedocument.spreadsheetml.sheet");
    assertThat(xlsx.getResponse().getHeader("Content-Disposition"))
        .isEqualTo("attachment; filename=\"active-loans_" + today + ".xlsx\"");
    try (XSSFWorkbook wb =
        new XSSFWorkbook(new ByteArrayInputStream(xlsx.getResponse().getContentAsByteArray()))) {
      boolean found = false;
      for (Row r : wb.getSheetAt(0)) {
        if (r.getCell(0) != null && loanNo.equals(r.getCell(0).toString())) {
          found = true;
          assertThat(r.getCell(8).getNumericCellValue()).isEqualTo(23000);
        }
      }
      assertThat(found).isTrue();
    }
    MvcResult plPdf = export(admin, "/api/v1/reports/profit-loss/export?format=pdf&compare=true");
    assertThat(plPdf.getResponse().getStatus()).isEqualTo(200);
    assertThat(ReportFixtures.pdfText(plPdf.getResponse().getContentAsByteArray()))
        .contains("Profit and loss")
        .contains("Net realised profit");

    // Access: employees never see business reports; scope is the token's.
    call(get("/api/v1/reports/active-loans").with(bearer(mine))).andExpect(status().isForbidden());
    call(get("/api/v1/reports/profit-loss/export?format=pdf").with(bearer(mine)))
        .andExpect(status().isForbidden());
    call(get("/api/v1/reports/active-loans")).andExpect(status().isUnauthorized());

    // Validation.
    call(get("/api/v1/reports/salaries").with(bearer(admin))).andExpect(status().isNotFound());
    call(get("/api/v1/reports/my-collections").with(bearer(admin)))
        .andExpect(status().isNotFound());
    call(get("/api/v1/reports/active-loans/export?format=csv").with(bearer(admin)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("format"));
    call(get("/api/v1/reports/collections?granularity=hour").with(bearer(admin)))
        .andExpect(status().isBadRequest());
    call(get("/api/v1/reports/collections?to=" + today.plusDays(1)).with(bearer(admin)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("to"));
    call(get("/api/v1/reports/active-loans?sort=password").with(bearer(admin)))
        .andExpect(status().isBadRequest());
    call(get("/api/v1/reports/active-loans?delinquency=late").with(bearer(admin)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("delinquency"));
    call(get("/api/v1/reports/closed-loans?status=active").with(bearer(admin)))
        .andExpect(status().isBadRequest());
    call(get("/api/v1/reports/cash-flow?account=safe").with(bearer(admin)))
        .andExpect(status().isBadRequest());
    call(get("/api/v1/reports/active-loans?employeeId=" + UUID.randomUUID()).with(bearer(admin)))
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("employeeId"));
    call(get("/api/v1/reports/active-loans?size=101").with(bearer(admin)))
        .andExpect(status().isBadRequest());
    call(get("/api/v1/me/reports/collections?date=" + today.plusDays(1)).with(bearer(mine)))
        .andExpect(status().isBadRequest());

    // Ten exports a minute per user. Drain what is left of the collector's bucket at once (a
    // loop of real exports is slow enough over the network for the bucket to refill), then the
    // next export is refused and not audited.
    for (int i = 0; i < ReportService.EXPORTS_PER_MINUTE; i++) {
      try {
        rateLimiter.consume(
            ReportService.EXPORT_LIMIT_KEY + collectorUser, ReportService.EXPORTS_PER_MINUTE);
      } catch (RateLimitedException e) {
        break;
      }
    }
    call(get("/api/v1/me/reports/collections/export?format=pdf").with(bearer(mine)))
        .andExpect(status().isTooManyRequests())
        .andExpect(header().exists("Retry-After"));
    assertThat(exportAudits(collectorUser)).isEqualTo(1);
    assertThat(export(admin, "/api/v1/reports/topups/export?format=xlsx").getResponse().getStatus())
        .as("each user has their own limit")
        .isEqualTo(200);
  }
}
