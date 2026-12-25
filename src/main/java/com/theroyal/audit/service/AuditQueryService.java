package com.theroyal.audit.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.AuditCatalogue;
import com.theroyal.audit.dto.AuditActor;
import com.theroyal.audit.dto.AuditLogDetail;
import com.theroyal.audit.dto.AuditLogItem;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.text.Texts;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Reads the audit log (A-27, A-07 activity, A-04 activity). Read-only: the table is append-only and
 * nothing here writes. Dates are IST business days; a day covers 00:00 to 24:00 IST.
 */
@Service
public class AuditQueryService {

  /**
   * List filters; all optional.
   *
   * @param actor the acting user's public id
   * @param actions stored action codes (any of them)
   * @param entityId exact entity id or number
   * @param q contains-search over entity id, action and request id
   * @param involving rows about one user: acted by them or recorded on their user or employee
   */
  public record Filter(
      LocalDate from,
      LocalDate to,
      UUID actor,
      String actorRole,
      List<String> actions,
      String entityType,
      String entityId,
      String q,
      Involving involving) {

    public static Filter involving(LocalDate from, LocalDate to, Involving who) {
      return new Filter(from, to, null, null, null, null, null, null, who);
    }
  }

  /** A user and, for an employee, their employee public id. */
  public record Involving(long userId, String userPublicId, String employeePublicId) {}

  /** API sort name → SQL column. */
  public static final Map<String, String> SORTS = Map.of("at", "a.at", "action", "a.action");

  private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

  /** Audit data holds decimals as numbers or strings; never read them as floating point. */
  private static final ObjectMapper JSON =
      new ObjectMapper().enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS);

  private static final TypeReference<LinkedHashMap<String, Object>> MAP = new TypeReference<>() {};

  private static final String FROM =
      " FROM audit_logs a LEFT JOIN users u ON u.id = a.actor_user_id";

  private static final String SELECT =
      "SELECT a.public_id, a.at, a.action, a.actor_role, a.entity_type, a.entity_id, a.ip,"
          + " a.user_agent, a.request_id, a.before_data::text AS before_json,"
          + " a.after_data::text AS after_json,"
          + " u.public_id AS actor_public_id, u.username, u.full_name"
          + FROM;

  private final NamedParameterJdbcTemplate jdbc;

  public AuditQueryService(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(readOnly = true)
  public Page<AuditLogItem> list(Filter f, Pageable pageable) {
    MapSqlParameterSource p = new MapSqlParameterSource();
    String where = where(f, p);
    Long total = jdbc.queryForObject("SELECT count(*)" + FROM + where, p, Long.class);
    p.addValue("limit", pageable.getPageSize());
    p.addValue("offset", pageable.getOffset());
    List<AuditLogItem> rows =
        jdbc.query(
            SELECT + where + orderBy(pageable) + " LIMIT :limit OFFSET :offset",
            p,
            (rs, i) -> item(rs));
    return new PageImpl<>(rows, pageable, total == null ? 0 : total);
  }

  /** Every matching row up to {@code limit + 1} (for exports, which refuse more than limit). */
  @Transactional(readOnly = true)
  public List<AuditLogItem> all(Filter f, int limit) {
    MapSqlParameterSource p = new MapSqlParameterSource("limit", limit + 1);
    return jdbc.query(
        SELECT + where(f, p) + " ORDER BY a.at DESC, a.id DESC LIMIT :limit",
        p,
        (rs, i) -> item(rs));
  }

  @Transactional(readOnly = true)
  public AuditLogDetail get(UUID id) {
    return jdbc
        .query(
            SELECT + " WHERE a.public_id = :id",
            new MapSqlParameterSource("id", id),
            (rs, i) -> {
              Map<String, Object> before = json(rs.getString("before_json"));
              Map<String, Object> after = json(rs.getString("after_json"));
              return new AuditLogDetail(
                  item(rs),
                  rs.getString("user_agent"),
                  rs.getString("request_id"),
                  before,
                  after,
                  AuditTexts.changes(before, after));
            })
        .stream()
        .findFirst()
        .orElseThrow(() -> new NotFoundException("Audit entry"));
  }

  // ------------------------------------------------------------------ internals

  private static String where(Filter f, MapSqlParameterSource p) {
    StringBuilder w = new StringBuilder(" WHERE true");
    if (f.from() != null) {
      w.append(" AND a.at >= :fromAt");
      p.addValue("fromAt", Timestamp.from(f.from().atStartOfDay(IST).toInstant()));
    }
    if (f.to() != null) {
      w.append(" AND a.at < :toAt");
      p.addValue("toAt", Timestamp.from(f.to().plusDays(1).atStartOfDay(IST).toInstant()));
    }
    if (f.actor() != null) {
      w.append(" AND u.public_id = :actor");
      p.addValue("actor", f.actor());
    }
    if (f.actorRole() != null) {
      w.append(" AND a.actor_role = :role");
      p.addValue("role", f.actorRole());
    }
    if (f.actions() != null && !f.actions().isEmpty()) {
      w.append(" AND a.action IN (:actions)");
      p.addValue("actions", f.actions());
    }
    if (f.entityType() != null) {
      w.append(" AND a.entity_type = :etype");
      p.addValue("etype", f.entityType());
    }
    if (f.entityId() != null) {
      w.append(" AND a.entity_id = :eid");
      p.addValue("eid", f.entityId());
    }
    String q = Texts.clean(f.q());
    if (q != null) {
      w.append(" AND (a.entity_id ILIKE :q OR a.action ILIKE :q OR a.request_id ILIKE :q)");
      p.addValue("q", Texts.likeContains(q));
    }
    Involving who = f.involving();
    if (who != null) {
      w.append(
          " AND (a.actor_user_id = :whoUser"
              + " OR (a.entity_type = 'USER' AND a.entity_id = :whoUserId)");
      p.addValue("whoUser", who.userId());
      p.addValue("whoUserId", who.userPublicId());
      if (who.employeePublicId() != null) {
        w.append(" OR (a.entity_type = 'EMPLOYEE' AND a.entity_id = :whoEmployee)");
        p.addValue("whoEmployee", who.employeePublicId());
      }
      w.append(")");
    }
    return w.toString();
  }

  private static String orderBy(Pageable pageable) {
    if (pageable.getSort().isUnsorted()) {
      return " ORDER BY a.at DESC, a.id DESC";
    }
    return " ORDER BY "
        + pageable.getSort().stream()
            .map(o -> o.getProperty() + (o.isAscending() ? " ASC" : " DESC"))
            .collect(Collectors.joining(", "))
        + ", a.id DESC";
  }

  private static AuditLogItem item(ResultSet rs) throws SQLException {
    String action = rs.getString("action");
    String entityType = rs.getString("entity_type");
    String entityId = rs.getString("entity_id");
    UUID actorId = rs.getObject("actor_public_id", UUID.class);
    String role = rs.getString("actor_role");
    AuditActor actor =
        actorId == null && role == null
            ? null
            : new AuditActor(actorId, rs.getString("username"), rs.getString("full_name"), role);
    return new AuditLogItem(
        rs.getObject("public_id", UUID.class),
        instant(rs.getTimestamp("at")),
        action,
        AuditCatalogue.label(action),
        group(action),
        actor,
        entityType,
        entityId,
        AuditTexts.link(entityType, entityId),
        AuditTexts.summary(json(rs.getString("before_json")), json(rs.getString("after_json"))),
        rs.getString("ip"));
  }

  private static String group(String action) {
    try {
      return AuditCatalogue.groupOf(AuditAction.valueOf(action)).name();
    } catch (IllegalArgumentException e) {
      return null;
    }
  }

  private static Instant instant(Timestamp t) {
    return t == null ? null : t.toInstant();
  }

  /** Parses an audit JSON object; a non-object value is kept under "value". */
  static Map<String, Object> json(String text) {
    if (text == null) {
      return null;
    }
    try {
      if (text.stripLeading().startsWith("{")) {
        return JSON.readValue(text, MAP);
      }
      Map<String, Object> wrapped = new LinkedHashMap<>();
      wrapped.put("value", JSON.readValue(text, Object.class));
      return wrapped;
    } catch (JsonProcessingException e) {
      throw new IllegalStateException("Unreadable audit data", e);
    }
  }

  /** Splits "A,B" and repeated parameters into one list of codes. */
  public static List<String> codes(List<String> raw) {
    List<String> out = new ArrayList<>();
    if (raw != null) {
      for (String r : raw) {
        for (String part : r.split(",")) {
          String s = part.strip();
          if (!s.isEmpty()) {
            out.add(s);
          }
        }
      }
    }
    return out;
  }
}
