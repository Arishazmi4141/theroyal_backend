package com.theroyal.expense;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.audit.entity.AuditLog;
import com.theroyal.audit.repository.AuditLogRepository;
import com.theroyal.employee.entity.Employee;
import com.theroyal.support.IntegrationTest;
import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * Expenses and their categories (A-22, A-29, spec §14): each category has its own account under
 * 5000; an expense posts one journal and is reversed, never edited; statements follow the ledger.
 */
class ExpenseIT extends IntegrationTest {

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

  ResultActions send(String path, Object body, UUID key) throws Exception {
    return call(
        post(path)
            .with(bearer(admin))
            .header("Idempotency-Key", key.toString())
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(body)));
  }

  JsonNode categories() throws Exception {
    return body(call(get("/api/v1/expense-categories").with(bearer(admin)))).get("data");
  }

  JsonNode category(String name) throws Exception {
    return StreamSupport.stream(categories().spliterator(), false)
        .filter(c -> c.get("name").asText().equals(name))
        .findFirst()
        .orElseThrow();
  }

  Map<String, Object> expense(String categoryId, String amount, String paidFrom) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("categoryId", categoryId);
    body.put("amount", amount);
    body.put("paidFrom", paidFrom);
    return body;
  }

  /** The lines of an expense's journals, as "code:debit:credit[:R]", original first. */
  List<String> journal(String expenseNo) {
    return jdbc.queryForList(
        "SELECT a.code || ':' || e.debit || ':' || e.credit || (CASE WHEN j.reversal_of_journal_id"
            + " IS NULL THEN '' ELSE ':R' END) FROM ledger_entries e"
            + " JOIN ledger_accounts a ON a.id = e.account_id"
            + " JOIN ledger_journals j ON j.id = e.journal_id"
            + " JOIN expenses x ON x.id = j.expense_id"
            + " WHERE x.expense_no = ? ORDER BY j.id, e.id",
        String.class,
        expenseNo);
  }

  // ------------------------------------------------------------------ tests

  @Test
  void categoriesAreSeededRenamedAndDeactivated() throws Exception {
    assertThat(categories())
        .extracting(c -> c.get("name").asText())
        .contains(
            "Salaries",
            "Fuel & travel",
            "Rent",
            "Mobile & internet",
            "Office & stationery",
            "Miscellaneous");
    assertThat(category("Salaries").get("accountCode").asText()).isEqualTo("5000-C001");

    JsonNode created =
        body(call(postJson("/api/v1/expense-categories", toJson(Map.of("name", "Vehicle repairs")))
                    .bearer(admin))
                .andExpect(status().isCreated()))
            .get("data");
    String id = created.get("id").asText();
    assertThat(created.get("accountCode").asText()).isEqualTo("5000-C007");
    assertThat(created.get("status").asText()).isEqualTo("ACTIVE");
    call(postJson("/api/v1/expense-categories", toJson(Map.of("name", "  vehicle REPAIRS ")))
            .bearer(admin))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("CATEGORY_EXISTS"));
    call(put("/api/v1/expense-categories/" + id)
            .with(bearer(admin))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(Map.of("name", "Vehicle upkeep", "version", 5))))
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("VERSION_CONFLICT"));
    call(put("/api/v1/expense-categories/" + id)
            .with(bearer(admin))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(Map.of("name", "Vehicle upkeep", "version", 0))))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.data.name").value("Vehicle upkeep"))
        .andExpect(jsonPath("$.data.version").value(1));
    assertThat(
            jdbc.queryForObject(
                "SELECT name || '|' || parent_code FROM ledger_accounts WHERE code = '5000-C007'",
                String.class))
        .isEqualTo("Expense — Vehicle upkeep|5000");

    call(postJson("/api/v1/expense-categories/" + id + "/deactivate", "{}").bearer(admin))
        .andExpect(jsonPath("$.data.status").value("INACTIVE"));
    call(get("/api/v1/expense-categories?status=INACTIVE").with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(1));
    send("/api/v1/expenses", expense(id, "100.00", "CASH"), UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("CATEGORY_INACTIVE"));
    call(postJson("/api/v1/expense-categories/" + id + "/activate", "{}").bearer(admin))
        .andExpect(jsonPath("$.data.status").value("ACTIVE"));
    assertThat(
            auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("EXPENSE_CATEGORY", id).stream()
                .map(AuditLog::getAction))
        .containsExactly(
            "EXPENSE_CATEGORY_CREATED",
            "EXPENSE_CATEGORY_UPDATED",
            "EXPENSE_CATEGORY_DEACTIVATED",
            "EXPENSE_CATEGORY_ACTIVATED");

    // The 5000 header rolls the new account up with the others.
    JsonNode chart = body(call(get("/api/v1/ledger/accounts").with(bearer(admin)))).get("data");
    assertThat(chart).filteredOn(a -> a.get("parentCode").asText().equals("5000")).hasSize(7);

    Employee employee = createEmployee();
    String collector = tokenFor(users.findById(employee.getUser().getId()).orElseThrow(), PASSWORD);
    call(get("/api/v1/expense-categories").with(bearer(collector)))
        .andExpect(status().isForbidden());
    call(get("/api/v1/expenses").with(bearer(collector))).andExpect(status().isForbidden());
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
    assertRefused("append-only", "DELETE FROM expense_categories WHERE public_id = ?::uuid", id);
    assertRefused(
        "never changes",
        "UPDATE expense_categories SET ledger_account_id = (SELECT id FROM ledger_accounts"
            + " WHERE code = '5000-C001') WHERE public_id = ?::uuid",
        id);
  }

  @Test
  void anExpensePostsOnceAndIsReversedWithAReason() throws Exception {
    String fuel = category("Fuel & travel").get("id").asText();
    Map<String, Object> capital = new LinkedHashMap<>();
    capital.put("amount", "10000.00");
    capital.put("account", "CASH");
    send("/api/v1/cash/capital-in", capital, UUID.randomUUID()).andExpect(status().isCreated());

    Map<String, Object> body = expense(fuel, "450.50", "CASH");
    body.put("expenseDate", today.minusDays(1).toString());
    body.put("payee", "Indian Oil");
    body.put("notes", "Bike fuel for the north route");
    UUID key = UUID.randomUUID();
    JsonNode x =
        body(send("/api/v1/expenses", body, key).andExpect(status().isCreated())).get("data");
    String no = x.get("expenseNo").asText();
    assertThat(no).matches("EX-" + today.minusDays(1).getYear() + "-\\d{5}");
    assertThat(x.get("status").asText()).isEqualTo("POSTED");
    assertThat(x.get("paidFrom").asText()).isEqualTo("CASH");
    assertThat(x.at("/category/accountCode").asText()).isEqualTo("5000-C002");
    assertThat(journal(no)).containsExactly("5000-C002:450.50:0.00", "1000:0.00:450.50");
    assertThat(
            jdbc.queryForObject(
                "SELECT txn_date FROM ledger_journals WHERE journal_no = ?",
                LocalDate.class,
                x.get("journalNo").asText()))
        .isEqualTo(today.minusDays(1));
    send("/api/v1/expenses", body, key)
        .andExpect(status().isCreated())
        .andExpect(header().string("Idempotent-Replayed", "true"))
        .andExpect(jsonPath("$.data.expenseNo").value(no));

    // Paying more than the books show must be acknowledged.
    String rent = category("Rent").get("id").asText();
    Map<String, Object> big = expense(rent, "1000000.00", "BANK");
    send("/api/v1/expenses", big, UUID.randomUUID())
        .andExpect(status().isUnprocessableEntity())
        .andExpect(jsonPath("$.error.code").value("WARNINGS_NOT_ACKNOWLEDGED"));
    big.put("acknowledgedWarnings", List.of("BALANCE_GOES_NEGATIVE"));
    String bigNo =
        body(send("/api/v1/expenses", big, UUID.randomUUID()).andExpect(status().isCreated()))
            .at("/data/expenseNo")
            .asText();
    assertThat(journal(bigNo)).containsExactly("5000-C003:1000000.00:0.00", "1100:0.00:1000000.00");

    Map<String, Object> future = expense(fuel, "1.00", "CASH");
    future.put("expenseDate", today.plusDays(1).toString());
    send("/api/v1/expenses", future, UUID.randomUUID())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("expenseDate"));
    send(
            "/api/v1/expenses",
            expense(UUID.randomUUID().toString(), "1.00", "CASH"),
            UUID.randomUUID())
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("categoryId"));
    send(
            "/api/v1/expenses",
            Map.of("categoryId", fuel, "amount", 5, "paidFrom", "CASH"),
            UUID.randomUUID())
        .andExpect(status().isBadRequest());

    call(get("/api/v1/expenses?paidFrom=CASH&q=indian").with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(1))
        .andExpect(jsonPath("$.data[0].expenseNo").value(no))
        .andExpect(jsonPath("$.data[0].payee").value("Indian Oil"));
    call(get("/api/v1/expenses?category=" + rent).with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(1));
    call(get("/api/v1/expenses?sort=amount,desc").with(bearer(admin)))
        .andExpect(jsonPath("$.data[0].expenseNo").value(bigNo));
    JsonNode summary =
        body(call(
                get("/api/v1/expenses/summary?from=" + today.minusDays(1) + "&to=" + today)
                    .with(bearer(admin))))
            .get("data");
    assertThat(summary.get("total").asText()).isEqualTo("1000450.50");
    assertThat(summary.get("count").asLong()).isEqualTo(2);
    assertThat(summary.at("/byCategory/0/name").asText()).isEqualTo("Rent");
    assertThat(summary.get("previousTo").asText()).isEqualTo(today.minusDays(2).toString());
    assertThat(summary.get("previousFrom").asText()).isEqualTo(today.minusDays(3).toString());

    // Reversal: dated today, pointing at the original journal.
    UUID reverseKey = UUID.randomUUID();
    Map<String, String> reason = Map.of("reason", "Paid by the customer, not the business");
    JsonNode reversed =
        body(send("/api/v1/expenses/" + no + "/reverse", reason, reverseKey)
                .andExpect(status().isCreated()))
            .get("data");
    assertThat(reversed.get("status").asText()).isEqualTo("REVERSED");
    assertThat(reversed.get("reversalJournalNo").asText()).startsWith("JV-");
    assertThat(journal(no))
        .containsExactly(
            "5000-C002:450.50:0.00",
            "1000:0.00:450.50",
            "1000:450.50:0.00:R",
            "5000-C002:0.00:450.50:R");
    assertThat(
            jdbc.queryForObject(
                "SELECT txn_date FROM ledger_journals WHERE journal_no = ?",
                LocalDate.class,
                reversed.get("reversalJournalNo").asText()))
        .isEqualTo(today);
    send("/api/v1/expenses/" + no + "/reverse", reason, reverseKey)
        .andExpect(status().isCreated())
        .andExpect(header().string("Idempotent-Replayed", "true"));
    send("/api/v1/expenses/" + no + "/reverse", reason, UUID.randomUUID())
        .andExpect(status().isConflict())
        .andExpect(jsonPath("$.error.code").value("EXPENSE_ALREADY_REVERSED"));
    call(get("/api/v1/expenses/summary?from=" + today.minusDays(1) + "&to=" + today)
            .with(bearer(admin)))
        .andExpect(jsonPath("$.data.total").value("1000000.00"));
    call(get("/api/v1/expenses?status=REVERSED").with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(1));

    // Statements: the 5000 header with its children; business cash with opening and running
    // balance.
    JsonNode statement =
        body(call(
                get("/api/v1/ledger/accounts/5000/statement?from="
                        + today.minusDays(1)
                        + "&to="
                        + today)
                    .with(bearer(admin))))
            .get("data");
    assertThat(statement.get("header").asBoolean()).isTrue();
    assertThat(statement.get("openingBalance").asText()).isEqualTo("0.00");
    assertThat(statement.get("totalDebit").asText()).isEqualTo("1000450.50");
    assertThat(statement.get("totalCredit").asText()).isEqualTo("450.50");
    assertThat(statement.get("closingBalance").asText()).isEqualTo("1000000.00");
    assertThat(statement.get("totalEntries").asLong()).isEqualTo(3);
    assertThat(statement.at("/entries/0/accountCode").asText()).isEqualTo("5000-C002");
    assertThat(statement.at("/entries/0/balance").asText()).isEqualTo("450.50");
    JsonNode cash =
        body(call(
                get("/api/v1/ledger/accounts/1000/statement?from="
                        + today
                        + "&to="
                        + today
                        + "&size=1&page=1")
                    .with(bearer(admin))))
            .get("data");
    assertThat(cash.get("openingBalance").asText()).isEqualTo("-450.50");
    assertThat(cash.get("totalEntries").asLong()).isEqualTo(2);
    assertThat(cash.get("entries")).hasSize(1);
    assertThat(cash.at("/entries/0/balance").asText()).isEqualTo("10000.00");
    assertThat(cash.get("closingBalance").asText()).isEqualTo("10000.00");
    call(get("/api/v1/ledger/accounts/9999/statement").with(bearer(admin)))
        .andExpect(status().isNotFound());
    call(get("/api/v1/ledger/accounts/1000/statement?from=" + today + "&to=" + today.minusDays(1))
            .with(bearer(admin)))
        .andExpect(status().isBadRequest());

    assertThat(
            auditLogs.findByEntityTypeAndEntityIdOrderByIdAsc("EXPENSE", no).stream()
                .map(AuditLog::getAction))
        .containsExactly("EXPENSE_POSTED", "EXPENSE_REVERSED");
    jdbc.execute("SET CONSTRAINTS ALL IMMEDIATE");
    assertRefused("append-only", "UPDATE expenses SET amount = 1 WHERE expense_no = ?", bigNo);
    assertRefused("append-only", "DELETE FROM expenses WHERE expense_no = ?", bigNo);
    assertRefused(
        "must be paid from",
        "INSERT INTO expenses (expense_no, category_id, amount, expense_date,"
            + " paid_from_account_id, created_by) SELECT 'EX-T-1', category_id, 1, current_date,"
            + " (SELECT id FROM ledger_accounts WHERE code = '1200'), created_by"
            + " FROM expenses WHERE expense_no = ?",
        bigNo);
    assertRefused(
        "has no EXPENSE journal",
        "INSERT INTO expenses (expense_no, category_id, amount, expense_date,"
            + " paid_from_account_id, created_by) SELECT 'EX-T-2', category_id, 1, current_date,"
            + " paid_from_account_id, created_by FROM expenses WHERE expense_no = ?",
        bigNo);
  }
}
