package com.theroyal.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.JsonNode;
import com.theroyal.employee.entity.Employee;
import com.theroyal.support.IntegrationTest;
import com.theroyal.user.entity.User;
import java.io.ByteArrayInputStream;
import java.time.Clock;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.openpdf.text.pdf.PdfReader;
import org.openpdf.text.pdf.parser.PdfTextExtractor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;

/**
 * The audit-log views (A-27): list, filters, detail with field changes, the action catalogue, the
 * PDF/Excel export and an employee's activity (A-07). Read-only views of the append-only log.
 */
class AuditLogIT extends IntegrationTest {

  @Autowired Clock clock;

  String admin;
  User adminUser;
  LocalDate today;

  @BeforeEach
  void setUp() throws Exception {
    adminUser = createUser("ADMIN", PASSWORD, false);
    admin = tokenFor(adminUser, PASSWORD);
    today = LocalDate.now(clock);
  }

  ResultActions list(String token, String query) throws Exception {
    return call(get("/api/v1/audit-logs" + query).with(bearer(token)));
  }

  JsonNode rows(String query) throws Exception {
    return body(list(admin, query).andExpect(status().isOk())).get("data");
  }

  /** A customer created and then edited through the API: two audit rows. */
  String customerWithAnEdit() throws Exception {
    Map<String, Object> create = new LinkedHashMap<>();
    create.put("fullName", "Asha Devi");
    create.put("mobile", "9876543210");
    create.put("address", "12 Market Road");
    create.put("city", "Agra");
    JsonNode c =
        body(call(postJson("/api/v1/customers", toJson(create)).bearer(admin))
                .andExpect(status().isCreated()))
            .get("data");
    String id = c.get("publicId").asText();
    Map<String, Object> update = new LinkedHashMap<>(create);
    update.put("version", c.get("version").asLong());
    update.put("city", "Mathura");
    update.put("joiningDate", c.get("joiningDate").asText());
    call(put("/api/v1/customers/" + id)
            .with(bearer(admin))
            .contentType(MediaType.APPLICATION_JSON)
            .content(toJson(update)))
        .andExpect(status().isOk());
    return id;
  }

  @Test
  void theLogIsListedFilteredAndShownWithItsChanges() throws Exception {
    String id = customerWithAnEdit();
    String mine = "?entityType=customer&entityId=" + id;

    JsonNode rows = rows(mine);
    assertThat(rows).hasSize(2);
    JsonNode updated = rows.get(0);
    JsonNode created = rows.get(1);
    assertThat(updated.get("action").asText()).isEqualTo("CUSTOMER_UPDATED");
    assertThat(updated.get("actionLabel").asText()).isEqualTo("Customer updated");
    assertThat(updated.get("group").asText()).isEqualTo("CUSTOMERS");
    assertThat(updated.get("summary").asText()).isEqualTo("Changed: city");
    assertThat(updated.get("link").asText()).isEqualTo("/admin/customers/" + id);
    assertThat(updated.at("/actor/userId").asText()).isEqualTo(adminUser.getPublicId().toString());
    assertThat(updated.at("/actor/username").asText()).isEqualTo(adminUser.getUsername());
    assertThat(updated.at("/actor/role").asText()).isEqualTo("ADMIN");
    assertThat(updated.get("id").asText()).hasSize(36);
    assertThat(created.get("action").asText()).isEqualTo("CUSTOMER_CREATED");
    // The list masks mobile numbers; the detail (admin, on screen) shows what was recorded.
    // JSONB keeps keys in its own order, so the "first values" follow that order.
    assertThat(created.get("summary").asText())
        .contains("city: Agra")
        .contains("mobile: XXXXXX3210")
        .doesNotContain("9876543210");

    JsonNode detail =
        body(call(get("/api/v1/audit-logs/" + updated.get("id").asText()).with(bearer(admin)))
                .andExpect(status().isOk()))
            .get("data");
    assertThat(detail.at("/entry/action").asText()).isEqualTo("CUSTOMER_UPDATED");
    assertThat(detail.at("/before/city").asText()).isEqualTo("Agra");
    assertThat(detail.at("/after/city").asText()).isEqualTo("Mathura");
    assertThat(detail.at("/changes/0/field").asText()).isEqualTo("city");
    assertThat(detail.at("/changes/0/changed").asBoolean()).isTrue();
    assertThat(detail.get("requestId").asText()).isNotBlank();
    JsonNode createdDetail =
        body(call(get("/api/v1/audit-logs/" + created.get("id").asText()).with(bearer(admin))))
            .get("data");
    assertThat(createdDetail.at("/after/mobile").asText()).isEqualTo("9876543210");
    assertThat(createdDetail.get("before").isNull()).isTrue();

    // Filters.
    assertThat(rows(mine + "&action=CUSTOMER_CREATED")).hasSize(1);
    assertThat(rows(mine + "&action=CUSTOMER_CREATED,CUSTOMER_UPDATED")).hasSize(2);
    assertThat(rows(mine + "&action=CUSTOMER_CREATED&action=CUSTOMER_UPDATED")).hasSize(2);
    assertThat(rows(mine + "&group=customers")).hasSize(2);
    assertThat(rows(mine + "&group=LOANS")).isEmpty();
    assertThat(rows(mine + "&actor=" + adminUser.getPublicId())).hasSize(2);
    assertThat(rows(mine + "&actor=" + UUID.randomUUID())).isEmpty();
    assertThat(rows(mine + "&actorRole=EMPLOYEE")).isEmpty();
    assertThat(rows(mine + "&from=" + today + "&to=" + today)).hasSize(2);
    assertThat(rows(mine + "&from=" + today.plusDays(1))).isEmpty();
    assertThat(rows(mine + "&to=" + today.minusDays(1))).isEmpty();
    assertThat(rows("?q=" + id.substring(0, 13))).hasSizeGreaterThanOrEqualTo(2);
    JsonNode asc = rows(mine + "&sort=at,asc");
    assertThat(asc.get(0).get("action").asText()).isEqualTo("CUSTOMER_CREATED");
    list(admin, mine + "&page=0&size=1")
        .andExpect(jsonPath("$.meta.totalElements").value(2))
        .andExpect(jsonPath("$.data.length()").value(1));
    // Signing in is audited too, with the user as the entity.
    assertThat(rows("?action=LOGIN_SUCCESS&actor=" + adminUser.getPublicId()))
        .anyMatch(r -> r.get("entityType").asText().equals("USER"));

    // The catalogue for the filter.
    JsonNode groups =
        body(call(get("/api/v1/audit-logs/actions").with(bearer(admin))).andExpect(status().isOk()))
            .get("data");
    assertThat(groups).hasSize(8);
    assertThat(groups.get(0).get("code").asText()).isEqualTo("SECURITY");
    assertThat(groups.findValuesAsText("code")).contains("LOAN_CANCELLED", "EXPORT_GENERATED");

    // Validation and access.
    list(admin, "?action=NO_SUCH")
        .andExpect(status().isBadRequest())
        .andExpect(jsonPath("$.error.details[0].field").value("action"));
    list(admin, "?group=NOPE").andExpect(status().isBadRequest());
    list(admin, "?from=" + today + "&to=" + today.minusDays(1)).andExpect(status().isBadRequest());
    list(admin, "?entityType=a-b").andExpect(status().isBadRequest());
    list(admin, "?sort=ip").andExpect(status().isBadRequest());
    list(admin, "?size=101").andExpect(status().isBadRequest());
    call(get("/api/v1/audit-logs/" + UUID.randomUUID()).with(bearer(admin)))
        .andExpect(status().isNotFound());
    call(get("/api/v1/audit-logs/not-a-uuid").with(bearer(admin)))
        .andExpect(status().isBadRequest());

    Employee e = createEmployee();
    String collector = tokenFor(users.findById(e.getUser().getId()).orElseThrow(), PASSWORD);
    list(collector, "").andExpect(status().isForbidden());
    call(get("/api/v1/audit-logs/actions").with(bearer(collector)))
        .andExpect(status().isForbidden());
    call(get("/api/v1/audit-logs/" + updated.get("id").asText()).with(bearer(collector)))
        .andExpect(status().isForbidden());
    call(get("/api/v1/audit-logs/export?format=pdf").with(bearer(collector)))
        .andExpect(status().isForbidden());
    call(get("/api/v1/audit-logs")).andExpect(status().isUnauthorized());

    // The log is never changed by reading it.
    assertThat(rows(mine)).hasSize(2);
  }

  @Test
  void theFilteredLogIsExportedAsPdfAndExcelAndTheExportIsAudited() throws Exception {
    String id = customerWithAnEdit();
    String query = "&entityType=CUSTOMER&entityId=" + id;

    byte[] pdf =
        call(get("/api/v1/audit-logs/export?format=pdf" + query).with(bearer(admin)))
            .andExpect(status().isOk())
            .andExpect(content().contentTypeCompatibleWith("application/pdf"))
            .andExpect(
                header()
                    .string(
                        "Content-Disposition",
                        "attachment; filename=\"audit-log_" + today + ".pdf\""))
            .andExpect(header().string("Cache-Control", "no-store"))
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
    String text;
    try (PdfReader reader = new PdfReader(pdf)) {
      text = new PdfTextExtractor(reader).getTextFromPage(1);
    }
    assertThat(text)
        .contains("Audit log")
        .contains("updated")
        .contains("Changed: city")
        .contains("XXXXXX3210")
        .doesNotContain("9876543210");

    byte[] xlsx =
        call(get("/api/v1/audit-logs/export?format=xlsx" + query + "&from=" + today)
                .with(bearer(admin)))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsByteArray();
    try (XSSFWorkbook book = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
      StringBuilder all = new StringBuilder();
      book.getSheetAt(0).forEach(row -> row.forEach(cell -> all.append(cell).append('|')));
      assertThat(all.toString()).contains("Customer created").contains("Customer updated");
    }

    // Each export is itself an audit row, with the rows it held.
    JsonNode exports = rows("?action=EXPORT_GENERATED&actor=" + adminUser.getPublicId());
    assertThat(exports).hasSize(2);
    assertThat(exports.get(0).get("entityId").asText()).isEqualTo("audit-log");
    assertThat(
            jdbc.queryForList(
                "SELECT (after_data->>'format') || ':' || (after_data->>'rows') FROM audit_logs"
                    + " WHERE action = 'EXPORT_GENERATED' AND entity_id = 'audit-log'"
                    + " AND actor_user_id = ? ORDER BY id",
                String.class,
                adminUser.getId()))
        .containsExactly("PDF:2", "XLSX:2");

    call(get("/api/v1/audit-logs/export?format=csv").with(bearer(admin)))
        .andExpect(status().isBadRequest());
    call(get("/api/v1/audit-logs/export?format=pdf&action=NOPE").with(bearer(admin)))
        .andExpect(status().isBadRequest());
  }

  @Test
  void anEmployeesActivityShowsWhatTheyDidAndWhatWasDoneToThem() throws Exception {
    Employee e = createEmployee();
    User user = users.findById(e.getUser().getId()).orElseThrow();
    String token = tokenFor(user, PASSWORD);
    Employee other = createEmployee();
    tokenFor(users.findById(other.getUser().getId()).orElseThrow(), PASSWORD);

    // The employee's own request is theirs; the admin's reset is about them.
    call(get("/api/v1/me/customers").with(bearer(token))).andExpect(status().isOk());
    call(post("/api/v1/employees/" + e.getPublicId() + "/reset-password").with(bearer(admin)))
        .andExpect(status().isOk());

    JsonNode activity =
        body(call(get("/api/v1/employees/" + e.getPublicId() + "/activity").with(bearer(admin)))
                .andExpect(status().isOk()))
            .get("data");
    assertThat(activity.findValuesAsText("action"))
        .containsExactly("PASSWORD_RESET_BY_ADMIN", "LOGIN_SUCCESS");
    assertThat(activity.get(0).at("/actor/username").asText()).isEqualTo(adminUser.getUsername());
    assertThat(activity.get(0).get("link").asText())
        .isEqualTo("/admin/employees/" + e.getPublicId());
    assertThat(activity.get(1).at("/actor/username").asText()).isEqualTo(user.getUsername());
    call(get("/api/v1/employees/" + e.getPublicId() + "/activity?from=" + today.plusDays(1))
            .with(bearer(admin)))
        .andExpect(jsonPath("$.data.length()").value(0));
    call(get("/api/v1/employees/" + UUID.randomUUID() + "/activity").with(bearer(admin)))
        .andExpect(status().isNotFound());
    call(get("/api/v1/employees/"
                + e.getPublicId()
                + "/activity?from="
                + today
                + "&to="
                + today.minusDays(1))
            .with(bearer(admin)))
        .andExpect(status().isBadRequest());
    String otherToken = tokenFor(users.findById(other.getUser().getId()).orElseThrow(), PASSWORD);
    call(get("/api/v1/employees/" + e.getPublicId() + "/activity").with(bearer(otherToken)))
        .andExpect(status().isForbidden());
  }
}
