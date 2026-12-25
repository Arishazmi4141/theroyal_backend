package com.theroyal.cash.service;

import com.theroyal.accounting.service.CashAccounts;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.cash.dto.CashDiscrepancyResponse;
import com.theroyal.cash.dto.DiscrepancySummary;
import com.theroyal.common.error.ConflictException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.money.Rupees;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.loan.calculation.Amounts;
import com.theroyal.notification.entity.NotificationType;
import com.theroyal.notification.service.NotificationService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageImpl;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Differences found at cash handovers (owner decision Q-15, D-119). A difference is recorded as a
 * PENDING SHORTAGE or EXCESS; the admin resolves it with remarks. Nothing is ever posted for it: a
 * shortage stays in the collector's cash-in-hand on the books, an excess takes it below zero.
 *
 * <p>Each collector has at most one pending discrepancy: a later handover is measured against the
 * whole cash-in-hand, so its figure includes the open difference and supersedes it. Resolved
 * differences stay on the books and are "accepted": later handovers are measured against the
 * cash-in-hand minus them, so they are not flagged again.
 */
@Service
public class CashDiscrepancyService {

  /** List filters; all optional. */
  public record Filter(String status, String kind, UUID employeeId, LocalDate from, LocalDate to) {}

  /** API sort name → SQL column. */
  public static final Map<String, String> SORTS =
      Map.of("date", "m.movement_date", "amount", "d.amount", "recordedAt", "d.created_at");

  /** The collector's open discrepancy, locked. */
  record Pending(long id, UUID publicId) {}

  private static final String SELECT =
      """
      SELECT d.public_id, d.kind, d.amount, d.status, d.remarks, d.closed_at, d.created_at,
             e.public_id AS e_id, e.employee_code, e.full_name AS e_name,
             m.movement_no, m.movement_date, m.status AS m_status, m.expected_amount,
             m.accepted_difference, m.amount AS m_amount, m.difference_reason,
             sm.movement_no AS superseded_by, cu.full_name AS closed_by_name,
             ru.full_name AS recorded_by_name
        FROM cash_discrepancies d
        JOIN cash_movements m ON m.id = d.movement_id
        JOIN employees e ON e.id = d.employee_id
        JOIN users ru ON ru.id = d.created_by
        LEFT JOIN cash_movements sm ON sm.id = d.superseded_by_movement_id
        LEFT JOIN users cu ON cu.id = d.closed_by
      """;

  private final NamedParameterJdbcTemplate jdbc;
  private final CashAccounts accounts;
  private final NotificationService notifications;
  private final AuditService audit;
  private final BusinessTime time;

  public CashDiscrepancyService(
      NamedParameterJdbcTemplate jdbc,
      CashAccounts accounts,
      NotificationService notifications,
      AuditService audit,
      BusinessTime time) {
    this.jdbc = jdbc;
    this.accounts = accounts;
    this.notifications = notifications;
    this.audit = audit;
    this.time = time;
  }

  // ------------------------------------------------------------------ reads

  @Transactional(readOnly = true)
  public CashDiscrepancyResponse get(UUID id) {
    return jdbc
        .query(
            SELECT + " WHERE d.public_id = :id",
            new MapSqlParameterSource("id", id),
            CashDiscrepancyService::row)
        .stream()
        .findFirst()
        .orElseThrow(() -> new NotFoundException("Cash discrepancy"));
  }

  @Transactional(readOnly = true)
  public Page<CashDiscrepancyResponse> list(Filter f, Pageable pageable) {
    StringBuilder where = new StringBuilder(" WHERE true");
    MapSqlParameterSource p = new MapSqlParameterSource();
    if (f.status() != null) {
      where.append(" AND d.status = :status");
      p.addValue("status", f.status());
    }
    if (f.kind() != null) {
      where.append(" AND d.kind = :kind");
      p.addValue("kind", f.kind());
    }
    if (f.employeeId() != null) {
      where.append(" AND e.public_id = :employee");
      p.addValue("employee", f.employeeId());
    }
    if (f.from() != null) {
      where.append(" AND m.movement_date >= :from");
      p.addValue("from", f.from());
    }
    if (f.to() != null) {
      where.append(" AND m.movement_date <= :to");
      p.addValue("to", f.to());
    }
    Long total =
        jdbc.queryForObject(
            "SELECT count(*) FROM cash_discrepancies d"
                + " JOIN cash_movements m ON m.id = d.movement_id"
                + " JOIN employees e ON e.id = d.employee_id"
                + where,
            p,
            Long.class);
    p.addValue("limit", pageable.getPageSize());
    p.addValue("offset", pageable.getOffset());
    List<CashDiscrepancyResponse> rows =
        jdbc.query(
            SELECT + where + orderBy(pageable) + " LIMIT :limit OFFSET :offset",
            p,
            CashDiscrepancyService::row);
    return new PageImpl<>(rows, pageable, total == null ? 0 : total);
  }

  @Transactional(readOnly = true)
  public DiscrepancySummary summary() {
    Map<String, Object> s =
        jdbc.queryForMap(
            """
            SELECT count(*) FILTER (WHERE d.status = 'PENDING' AND d.kind = 'SHORTAGE') AS ps,
                   coalesce(sum(d.amount) FILTER (
                       WHERE d.status = 'PENDING' AND d.kind = 'SHORTAGE'), 0) AS psa,
                   count(*) FILTER (WHERE d.status = 'PENDING' AND d.kind = 'EXCESS') AS pe,
                   coalesce(sum(d.amount) FILTER (
                       WHERE d.status = 'PENDING' AND d.kind = 'EXCESS'), 0) AS pea,
                   coalesce(sum(d.amount) FILTER (WHERE d.status = 'RESOLVED'
                       AND d.kind = 'SHORTAGE' AND m.status = 'POSTED'), 0) AS acs,
                   coalesce(sum(d.amount) FILTER (WHERE d.status = 'RESOLVED'
                       AND d.kind = 'EXCESS' AND m.status = 'POSTED'), 0) AS ace
              FROM cash_discrepancies d JOIN cash_movements m ON m.id = d.movement_id
            """,
            Map.of());
    return new DiscrepancySummary(
        ((Number) s.get("ps")).intValue(),
        money((BigDecimal) s.get("psa")),
        ((Number) s.get("pe")).intValue(),
        money((BigDecimal) s.get("pea")),
        money((BigDecimal) s.get("acs")),
        money((BigDecimal) s.get("ace")));
  }

  // ------------------------------------------------------------------ resolve

  /**
   * Closes a pending difference with the admin's remarks. Nothing is posted (Q-15): the books keep
   * the difference, and later handovers no longer flag it.
   */
  @Transactional
  public CashDiscrepancyResponse resolve(
      UUID id, String remarks, AuthenticatedUser me, ClientInfo client) {
    String text = Texts.clean(remarks);
    if (text == null || text.length() < 5) {
      throw ValidationFailedException.of("remarks", "must be at least 5 characters");
    }
    MapSqlParameterSource p = new MapSqlParameterSource("id", id);
    Map<String, Object> d =
        jdbc
            .queryForList(
                "SELECT d.id, d.employee_id, d.kind, d.amount, d.status, m.movement_no,"
                    + " e.user_id FROM cash_discrepancies d"
                    + " JOIN cash_movements m ON m.id = d.movement_id"
                    + " JOIN employees e ON e.id = d.employee_id WHERE d.public_id = :id",
                p)
            .stream()
            .findFirst()
            .orElseThrow(() -> new NotFoundException("Cash discrepancy"));
    long employeeId = ((Number) d.get("employee_id")).longValue();
    // Same lock as a handover: what is accepted must not change under one being recorded.
    accounts.existingEmployeeCash(employeeId).ifPresent(a -> accounts.lock(a.id()));
    String status =
        jdbc.queryForObject(
            "SELECT status FROM cash_discrepancies WHERE id = :d FOR UPDATE",
            new MapSqlParameterSource("d", d.get("id")),
            String.class);
    if (!"PENDING".equals(status)) {
      throw new ConflictException(
          "DISCREPANCY_NOT_PENDING", "This difference is already " + status.toLowerCase());
    }
    jdbc.update(
        "UPDATE cash_discrepancies SET status = 'RESOLVED', remarks = :remarks, closed_by = :by,"
            + " closed_at = :at WHERE id = :d",
        new MapSqlParameterSource("d", d.get("id"))
            .addValue("remarks", text)
            .addValue("by", me.userId())
            .addValue("at", Timestamp.from(time.now())));
    String kind = (String) d.get("kind");
    BigDecimal amount = (BigDecimal) d.get("amount");
    String movementNo = (String) d.get("movement_no");
    Map<String, Object> before = new LinkedHashMap<>();
    before.put("status", "PENDING");
    Map<String, Object> after = new LinkedHashMap<>();
    after.put("status", "RESOLVED");
    after.put("kind", kind);
    after.put("amount", amount.toPlainString());
    after.put("movementNo", movementNo);
    after.put("remarks", text);
    audit.record(
        AuditEntry.of(AuditAction.CASH_DISCREPANCY_RESOLVED)
            .actor(me.userId(), me.role())
            .entity("CASH_DISCREPANCY", id.toString())
            .before(before)
            .after(after)
            .client(client)
            .build());
    notifications.notifyUser(
        ((Number) d.get("user_id")).longValue(),
        NotificationType.SYSTEM,
        "Cash difference resolved: " + movementNo,
        "The "
            + Rupees.format(amount)
            + " "
            + kind.toLowerCase()
            + " at handover "
            + movementNo
            + " was resolved. Remarks: "
            + text,
        "/employee/profile");
    return get(id);
  }

  // ------------------------------------------------------------------ used by handovers

  /** Resolved differences on handovers still in force (shortage +, excess −). */
  @Transactional(propagation = Propagation.MANDATORY)
  BigDecimal accepted(long employeeId) {
    return money(
        jdbc.queryForObject(
            "SELECT cash_accepted_difference(:e)",
            new MapSqlParameterSource("e", employeeId),
            BigDecimal.class));
  }

  @Transactional(propagation = Propagation.MANDATORY)
  Optional<Pending> pending(long employeeId) {
    return jdbc
        .query(
            "SELECT id, public_id FROM cash_discrepancies"
                + " WHERE employee_id = :e AND status = 'PENDING' FOR UPDATE",
            new MapSqlParameterSource("e", employeeId),
            (rs, i) -> new Pending(rs.getLong("id"), rs.getObject("public_id", UUID.class)))
        .stream()
        .findFirst();
  }

  /** The new handover's figure includes the open difference, so it replaces it. */
  @Transactional(propagation = Propagation.MANDATORY)
  void supersede(Pending pending, long movementId, long actorUserId) {
    jdbc.update(
        "UPDATE cash_discrepancies SET status = 'SUPERSEDED', superseded_by_movement_id = :m,"
            + " closed_by = :by, closed_at = :at WHERE id = :d",
        new MapSqlParameterSource("d", pending.id())
            .addValue("m", movementId)
            .addValue("by", actorUserId)
            .addValue("at", Timestamp.from(time.now())));
  }

  @Transactional(propagation = Propagation.MANDATORY)
  void record(long movementId, long employeeId, String kind, BigDecimal amount, long actorUserId) {
    jdbc.update(
        "INSERT INTO cash_discrepancies (movement_id, employee_id, kind, amount, created_by)"
            + " VALUES (:m, :e, :kind, :amount, :by)",
        new MapSqlParameterSource("m", movementId)
            .addValue("e", employeeId)
            .addValue("kind", kind)
            .addValue("amount", amount)
            .addValue("by", actorUserId));
  }

  /** A reversed handover's pending difference never happened. */
  @Transactional(propagation = Propagation.MANDATORY)
  void cancelFor(long movementId, String reason, long actorUserId) {
    jdbc.update(
        "UPDATE cash_discrepancies SET status = 'CANCELLED', remarks = :remarks, closed_by = :by,"
            + " closed_at = :at WHERE movement_id = :m AND status = 'PENDING'",
        new MapSqlParameterSource("m", movementId)
            .addValue("remarks", "Handover reversed: " + reason)
            .addValue("by", actorUserId)
            .addValue("at", Timestamp.from(time.now())));
  }

  // ------------------------------------------------------------------ helpers

  static String orderBy(Pageable pageable) {
    if (pageable.getSort().isUnsorted()) {
      return " ORDER BY d.created_at DESC, d.id DESC";
    }
    return " ORDER BY "
        + pageable.getSort().stream()
            .map(o -> o.getProperty() + (o.isAscending() ? " ASC" : " DESC"))
            .collect(Collectors.joining(", "))
        + ", d.id DESC";
  }

  private static BigDecimal money(BigDecimal value) {
    return value == null ? Amounts.ZERO : value.setScale(2);
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp t = rs.getTimestamp(column);
    return t == null ? null : t.toInstant();
  }

  private static CashDiscrepancyResponse row(ResultSet rs, int i) throws SQLException {
    return new CashDiscrepancyResponse(
        rs.getObject("public_id", UUID.class),
        rs.getString("kind"),
        rs.getBigDecimal("amount"),
        rs.getString("status"),
        new CashDiscrepancyResponse.Employee(
            rs.getObject("e_id", UUID.class),
            rs.getString("employee_code"),
            rs.getString("e_name")),
        new CashDiscrepancyResponse.Handover(
            rs.getString("movement_no"),
            rs.getObject("movement_date", LocalDate.class),
            rs.getString("m_status"),
            rs.getBigDecimal("expected_amount"),
            rs.getBigDecimal("accepted_difference"),
            rs.getBigDecimal("m_amount")),
        rs.getString("difference_reason"),
        rs.getString("remarks"),
        rs.getString("superseded_by"),
        rs.getString("closed_by_name"),
        instant(rs, "closed_at"),
        rs.getString("recorded_by_name"),
        instant(rs, "created_at"));
  }
}
