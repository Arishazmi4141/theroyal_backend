package com.theroyal.audit.service;

import com.theroyal.audit.AuditAction;
import com.theroyal.audit.AuditCatalogue;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.text.Texts;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/** Validates the audit-log query parameters (A-27) into a {@link AuditQueryService.Filter}. */
public final class AuditFilters {

  private static final Pattern CODE = Pattern.compile("[A-Z][A-Z_]{0,39}");
  private static final int MAX_ENTITY_ID = 64;

  private AuditFilters() {}

  /**
   * @param actions action codes, comma separated or repeated; each must be a known action
   * @param group an {@link AuditCatalogue.Group}: keeps its actions (combined with {@code actions}
   *     they must be in both)
   */
  public static AuditQueryService.Filter parse(
      LocalDate from,
      LocalDate to,
      UUID actor,
      String actorRole,
      List<String> actions,
      String group,
      String entityType,
      String entityId,
      String q) {
    if (from != null && to != null && from.isAfter(to)) {
      throw ValidationFailedException.of("from", "must not be after to");
    }
    List<String> codes = AuditQueryService.codes(actions);
    for (String c : codes) {
      try {
        AuditAction.valueOf(c);
      } catch (IllegalArgumentException e) {
        throw ValidationFailedException.of("action", "unknown action '" + c + "'");
      }
    }
    if (group != null && !group.isBlank()) {
      AuditCatalogue.Group g;
      try {
        g = AuditCatalogue.Group.valueOf(group.strip().toUpperCase(Locale.ROOT));
      } catch (IllegalArgumentException e) {
        throw ValidationFailedException.of("group", "unknown group '" + group.strip() + "'");
      }
      List<String> ofGroup = AuditCatalogue.actionsOf(g);
      if (codes.isEmpty()) {
        codes = ofGroup;
      } else {
        codes = new ArrayList<>(codes);
        codes.retainAll(ofGroup);
        if (codes.isEmpty()) {
          throw ValidationFailedException.of("action", "none of the actions is in group " + g);
        }
      }
    }
    return new AuditQueryService.Filter(
        from,
        to,
        actor,
        code(actorRole, "actorRole"),
        codes,
        code(entityType, "entityType"),
        entityId(entityId),
        q,
        null);
  }

  private static String code(String raw, String field) {
    String s = Texts.clean(raw);
    if (s == null) {
      return null;
    }
    s = s.toUpperCase(Locale.ROOT);
    if (!CODE.matcher(s).matches()) {
      throw ValidationFailedException.of(field, "must be a code such as LOAN or ADMIN");
    }
    return s;
  }

  private static String entityId(String raw) {
    String s = Texts.clean(raw);
    if (s != null && s.length() > MAX_ENTITY_ID) {
      throw ValidationFailedException.of("entityId", "must be at most 64 characters");
    }
    return s;
  }
}
