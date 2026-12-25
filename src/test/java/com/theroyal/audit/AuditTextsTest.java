package com.theroyal.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theroyal.audit.dto.AuditLogDetail.FieldChange;
import com.theroyal.audit.service.AuditFilters;
import com.theroyal.audit.service.AuditQueryService;
import com.theroyal.audit.service.AuditTexts;
import com.theroyal.common.error.ValidationFailedException;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** Audit-log summaries, field changes, links, the action catalogue and filter validation. */
class AuditTextsTest {

  static Map<String, Object> map(Object... kv) {
    Map<String, Object> m = new LinkedHashMap<>();
    for (int i = 0; i < kv.length; i += 2) {
      m.put((String) kv[i], kv[i + 1]);
    }
    return m;
  }

  @Test
  void anUpdateListsTheChangedFieldsAndNumbersCompareByValue() {
    Map<String, Object> before = map("city", "Agra", "amount", new BigDecimal("200"), "x", 1);
    Map<String, Object> after = map("city", "Mathura", "amount", new BigDecimal("200.00"), "x", 1);
    assertThat(AuditTexts.summary(before, after)).isEqualTo("Changed: city");
    List<FieldChange> changes = AuditTexts.changes(before, after);
    assertThat(changes).extracting(FieldChange::field).containsExactly("city", "amount", "x");
    assertThat(changes).extracting(FieldChange::changed).containsExactly(true, false, false);
    assertThat(AuditTexts.summary(map("a", 1), map("a", 1))).isEqualTo("No field changed");
  }

  @Test
  void aCreationShowsItsFirstScalarValuesWithMobilesMasked() {
    Map<String, Object> after =
        map(
            "customerRef", "TR-C-00001",
            "fullName", "Asha Devi",
            "altMobile", null,
            "nested", Map.of("k", "v"),
            "list", List.of(1),
            "mobile", "9876543210",
            "address", "12 Market Road",
            "city", "Agra");
    assertThat(AuditTexts.summary(null, after))
        .isEqualTo(
            "customerRef: TR-C-00001 · fullName: Asha Devi · mobile: XXXXXX3210"
                + " · address: 12 Market Road");
    // Only one side recorded: no field is "changed".
    assertThat(AuditTexts.changes(null, after)).noneMatch(FieldChange::changed);
    assertThat(AuditTexts.summary(map("status", "ACTIVE"), null)).isEqualTo("status: ACTIVE");
    assertThat(AuditTexts.summary(null, null)).isNull();
    assertThat(AuditTexts.summary(null, map("only", Map.of()))).isNull();
    assertThat(AuditTexts.maskMobile("123")).isEqualTo("123");
  }

  @Test
  void longSummariesAndValuesAreCut() {
    String longText = "x".repeat(100);
    String s = AuditTexts.summary(null, map("note", longText));
    assertThat(s).hasSize("note: ".length() + 40).endsWith("…");
    Map<String, Object> many = new LinkedHashMap<>();
    Map<String, Object> other = new LinkedHashMap<>();
    for (int i = 0; i < 40; i++) {
      many.put("field" + i, 1);
      other.put("field" + i, 2);
    }
    assertThat(AuditTexts.summary(many, other)).hasSize(AuditTexts.MAX_SUMMARY).endsWith("…");
  }

  @Test
  void entitiesLinkToTheirPages() {
    assertThat(AuditTexts.link("LOAN", "DL-2026-00001"))
        .isEqualTo("/admin/loans/daily/DL-2026-00001");
    assertThat(AuditTexts.link("LOAN", "ML-2026-00002"))
        .isEqualTo("/admin/loans/monthly/ML-2026-00002");
    assertThat(AuditTexts.link("LOAN", "XX-1")).isNull();
    assertThat(AuditTexts.link("PAYMENT", "RC-261208-0001"))
        .isEqualTo("/admin/collections/RC-261208-0001");
    assertThat(AuditTexts.link("CUSTOMER", "abc")).isEqualTo("/admin/customers/abc");
    assertThat(AuditTexts.link("JOB_RUN", "2026-12-08")).isNull();
    assertThat(AuditTexts.link(null, "x")).isNull();
  }

  @Test
  void everyActionIsInExactlyOneGroup() {
    Set<String> seen = new HashSet<>();
    for (AuditCatalogue.GroupInfo g : AuditCatalogue.groups()) {
      for (AuditCatalogue.ActionInfo a : g.actions()) {
        assertThat(seen.add(a.code())).as(a.code()).isTrue();
      }
    }
    assertThat(seen)
        .containsExactlyInAnyOrderElementsOf(
            Arrays.stream(AuditAction.values()).map(Enum::name).toList());
    assertThat(AuditCatalogue.label("LOAN_CANCELLED")).isEqualTo("Loan cancelled");
    assertThat(AuditCatalogue.groupOf(AuditAction.PAYMENT_POSTED))
        .isEqualTo(AuditCatalogue.Group.COLLECTIONS);
  }

  @Test
  void filtersAreValidated() {
    AuditQueryService.Filter f =
        AuditFilters.parse(
            null,
            null,
            null,
            "admin",
            List.of("LOAN_CREATED,LOAN_CLOSED", "PAYMENT_POSTED"),
            "loans",
            "loan",
            " DL-2026-00001 ",
            null);
    assertThat(f.actions()).containsExactly("LOAN_CREATED", "LOAN_CLOSED");
    assertThat(f.actorRole()).isEqualTo("ADMIN");
    assertThat(f.entityType()).isEqualTo("LOAN");
    assertThat(f.entityId()).isEqualTo("DL-2026-00001");
    assertThat(
            AuditFilters.parse(null, null, null, null, null, "SECURITY", null, null, null)
                .actions())
        .contains("LOGIN_FAILED")
        .doesNotContain("LOAN_CREATED");

    assertThatThrownBy(() -> parse(List.of("NO_SUCH_ACTION"), null, null))
        .isInstanceOf(ValidationFailedException.class);
    assertThatThrownBy(() -> parse(null, "NOPE", null))
        .isInstanceOf(ValidationFailedException.class);
    assertThatThrownBy(() -> parse(List.of("PAYMENT_POSTED"), "LOANS", null))
        .isInstanceOf(ValidationFailedException.class);
    assertThatThrownBy(() -> parse(null, null, "loan; drop"))
        .isInstanceOf(ValidationFailedException.class);
    assertThatThrownBy(() ->
            AuditFilters.parse(
                LocalDate.of(2026, 12, 8),
                LocalDate.of(2026, 12, 7),
                null,
                null,
                null,
                null,
                null,
                null,
                null))
        .isInstanceOf(ValidationFailedException.class);
    assertThatThrownBy(() ->
            AuditFilters.parse(null, null, null, null, null, null, null, "x".repeat(65), null))
        .isInstanceOf(ValidationFailedException.class);
  }

  private static AuditQueryService.Filter parse(
      List<String> actions, String group, String entityType) {
    return AuditFilters.parse(null, null, null, null, actions, group, entityType, null, null);
  }
}
