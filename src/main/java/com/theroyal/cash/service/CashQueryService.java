package com.theroyal.cash.service;

import com.theroyal.accounting.service.CashAccounts;
import com.theroyal.cash.dto.CashMovementResponse;
import com.theroyal.cash.dto.CashPositions;
import com.theroyal.cash.dto.CashReconciliation;
import com.theroyal.cash.dto.MyCashResponse;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.employee.entity.Employee;
import com.theroyal.employee.repository.EmployeeRepository;
import com.theroyal.loan.calculation.Amounts;
import com.theroyal.security.AuthenticatedUser;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Comparator;
import java.util.HashMap;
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
import org.springframework.transaction.annotation.Transactional;

/** Cash movements, positions and employee cash reconciliation, read from the ledger (A-24). */
@Service
public class CashQueryService {

  /** Movement list filters; all optional. */
  public record Filter(
      List<CashMovementType> types, LocalDate from, LocalDate to, UUID employeeId, String status) {}

  /** API sort name → SQL column. */
  public static final Map<String, String> SORTS =
      Map.of("date", "m.movement_date", "amount", "m.amount", "createdAt", "m.created_at");

  private static final String SELECT =
      """
      SELECT m.public_id, m.movement_no, m.type, m.amount, m.movement_date,
             fa.code AS f_code, fa.name AS f_name, ta.code AS t_code, ta.name AS t_name,
             e.public_id AS e_id, e.employee_code, e.full_name AS e_name,
             m.expected_amount, m.accepted_difference, m.difference_reason, m.reference_no,
             m.notes, m.status, d.public_id AS d_id, d.kind AS d_kind, d.amount AS d_amount,
             d.status AS d_status,
             (SELECT j.journal_no FROM ledger_journals j
               WHERE j.cash_movement_id = m.id AND j.reversal_of_journal_id IS NULL) AS journal_no,
             (SELECT j.journal_no FROM ledger_journals j
               WHERE j.cash_movement_id = m.id AND j.reversal_of_journal_id IS NOT NULL)
                 AS reversal_journal_no,
             m.reversal_reason, m.reversed_at, ru.full_name AS reversed_by_name,
             cu.full_name AS created_by_name, m.created_at
        FROM cash_movements m
        JOIN ledger_accounts fa ON fa.id = m.from_account_id
        JOIN ledger_accounts ta ON ta.id = m.to_account_id
        JOIN users cu ON cu.id = m.created_by
        LEFT JOIN employees e ON e.id = m.employee_id
        LEFT JOIN users ru ON ru.id = m.reversed_by
        LEFT JOIN cash_discrepancies d ON d.movement_id = m.id
      """;

  private final NamedParameterJdbcTemplate jdbc;
  private final CashAccounts accounts;
  private final EmployeeRepository employees;
  private final BusinessTime time;

  public CashQueryService(
      NamedParameterJdbcTemplate jdbc,
      CashAccounts accounts,
      EmployeeRepository employees,
      BusinessTime time) {
    this.jdbc = jdbc;
    this.accounts = accounts;
    this.employees = employees;
    this.time = time;
  }

  @Transactional(readOnly = true)
  public CashMovementResponse get(String movementNo) {
    return jdbc
        .query(
            SELECT + " WHERE m.movement_no = :no",
            new MapSqlParameterSource("no", movementNo),
            CashQueryService::movement)
        .stream()
        .findFirst()
        .orElseThrow(() -> new NotFoundException("Cash movement"));
  }

  @Transactional(readOnly = true)
  public Page<CashMovementResponse> list(Filter f, Pageable pageable) {
    StringBuilder where = new StringBuilder(" WHERE true");
    MapSqlParameterSource p = new MapSqlParameterSource();
    if (f.types() != null && !f.types().isEmpty()) {
      where.append(" AND m.type IN (:types)");
      p.addValue("types", f.types().stream().map(Enum::name).toList());
    }
    if (f.from() != null) {
      where.append(" AND m.movement_date >= :from");
      p.addValue("from", f.from());
    }
    if (f.to() != null) {
      where.append(" AND m.movement_date <= :to");
      p.addValue("to", f.to());
    }
    if (f.employeeId() != null) {
      where.append(" AND e.public_id = :employee");
      p.addValue("employee", f.employeeId());
    }
    if (f.status() != null) {
      where.append(" AND m.status = :status");
      p.addValue("status", f.status());
    }
    Long total =
        jdbc.queryForObject(
            "SELECT count(*) FROM cash_movements m"
                + " LEFT JOIN employees e ON e.id = m.employee_id"
                + where,
            p,
            Long.class);
    p.addValue("limit", pageable.getPageSize());
    p.addValue("offset", pageable.getOffset());
    List<CashMovementResponse> rows =
        jdbc.query(
            SELECT + where + orderBy(pageable) + " LIMIT :limit OFFSET :offset",
            p,
            CashQueryService::movement);
    return new PageImpl<>(rows, pageable, total == null ? 0 : total);
  }

  /** Every balance per the ledger, today. */
  @Transactional(readOnly = true)
  public CashPositions positions() {
    Map<String, BigDecimal> system = new HashMap<>();
    jdbc.query(
        """
        SELECT a.code, coalesce(sum(le.debit - le.credit), 0) AS bal
          FROM ledger_accounts a LEFT JOIN ledger_entries le ON le.account_id = a.id
         WHERE a.code IN ('1000', '1100', '3000', '3100')
         GROUP BY a.code
        """,
        rs -> {
          system.put(rs.getString("code"), money(rs.getBigDecimal("bal")));
        });
    List<CashPositions.EmployeeCash> people =
        jdbc.query(
            """
            SELECT e.public_id, e.employee_code, e.full_name, e.status, a.code,
                   coalesce((SELECT sum(le.debit - le.credit) FROM ledger_entries le
                              WHERE le.account_id = a.id), 0) AS in_hand,
                   cash_accepted_difference(e.id) AS accepted,
                   pd.public_id AS pd_id, pd.kind AS pd_kind, pd.amount AS pd_amount,
                   pm.movement_no AS pd_movement,
                   (SELECT max(m.movement_date) FROM cash_movements m
                     WHERE m.employee_id = e.id AND m.type = 'HANDOVER' AND m.status = 'POSTED')
                       AS last_handover
              FROM ledger_accounts a JOIN employees e ON e.id = a.employee_id
              LEFT JOIN cash_discrepancies pd ON pd.employee_id = e.id AND pd.status = 'PENDING'
              LEFT JOIN cash_movements pm ON pm.id = pd.movement_id
             WHERE a.parent_code = '1010'
            """,
            Map.of(),
            (rs, i) -> {
              BigDecimal inHand = money(rs.getBigDecimal("in_hand"));
              BigDecimal accepted = money(rs.getBigDecimal("accepted"));
              UUID pending = rs.getObject("pd_id", UUID.class);
              return new CashPositions.EmployeeCash(
                  rs.getObject("public_id", UUID.class),
                  rs.getString("employee_code"),
                  rs.getString("full_name"),
                  rs.getString("status"),
                  rs.getString("code"),
                  inHand,
                  accepted,
                  inHand.subtract(accepted),
                  pending == null
                      ? null
                      : new CashPositions.PendingDiscrepancy(
                          pending,
                          rs.getString("pd_kind"),
                          rs.getBigDecimal("pd_amount"),
                          rs.getString("pd_movement")),
                  rs.getObject("last_handover", LocalDate.class));
            });
    people =
        people.stream()
            .sorted(
                Comparator.comparing(CashPositions.EmployeeCash::inHand)
                    .reversed()
                    .thenComparing(CashPositions.EmployeeCash::employeeCode))
            .toList();
    BigDecimal cash = system.getOrDefault("1000", Amounts.ZERO);
    BigDecimal bank = system.getOrDefault("1100", Amounts.ZERO);
    BigDecimal withEmployees =
        people.stream()
            .map(CashPositions.EmployeeCash::inHand)
            .reduce(Amounts.ZERO, BigDecimal::add);
    BigDecimal capitalIn = system.getOrDefault("3000", Amounts.ZERO).negate();
    BigDecimal drawings = system.getOrDefault("3100", Amounts.ZERO);
    return new CashPositions(
        time.today(),
        cash,
        bank,
        withEmployees,
        cash.add(bank).add(withEmployees),
        people,
        money(capitalIn),
        drawings,
        money(capitalIn.subtract(drawings)));
  }

  /** Each collector's cash for one day, from the ledger (spec §16). */
  @Transactional(readOnly = true)
  public CashReconciliation reconciliation(LocalDate date) {
    MapSqlParameterSource p = new MapSqlParameterSource("d", date);
    Map<Long, Integer> handoverCounts = new HashMap<>();
    Map<Long, BigDecimal> shortages = new HashMap<>();
    Map<Long, BigDecimal> excesses = new HashMap<>();
    jdbc.query(
        """
        WITH day AS (
            SELECT m.id, m.employee_id,
                   count(*) OVER (PARTITION BY m.employee_id) AS n,
                   row_number() OVER (PARTITION BY m.employee_id ORDER BY m.id DESC) AS latest
              FROM cash_movements m
             WHERE m.type = 'HANDOVER' AND m.status = 'POSTED' AND m.movement_date = :d)
        SELECT day.employee_id, day.n,
               CASE WHEN d.kind = 'SHORTAGE' THEN d.amount END AS shortage,
               CASE WHEN d.kind = 'EXCESS' THEN d.amount END AS excess
          FROM day LEFT JOIN cash_discrepancies d ON d.movement_id = day.id
         WHERE day.latest = 1
        """,
        p,
        rs -> {
          handoverCounts.put(rs.getLong("employee_id"), rs.getInt("n"));
          shortages.put(rs.getLong("employee_id"), money(rs.getBigDecimal("shortage")));
          excesses.put(rs.getLong("employee_id"), money(rs.getBigDecimal("excess")));
        });
    List<CashReconciliation.Row> rows =
        jdbc.query(
            """
            SELECT e.id, e.public_id, e.employee_code, e.full_name, a.code,
                   coalesce(sum(le.debit - le.credit) FILTER (WHERE j.txn_date < :d), 0) AS opening,
                   coalesce(sum(le.debit) FILTER (
                       WHERE j.txn_date = :d AND j.txn_type = 'COLLECTION'), 0) AS collected,
                   coalesce(sum(le.credit) FILTER (
                       WHERE j.txn_date = :d AND j.txn_type = 'COLLECTION_REVERSAL'), 0) AS reversed,
                   coalesce(sum(le.credit - le.debit) FILTER (
                       WHERE j.txn_date = :d AND j.txn_type = 'CASH_HANDOVER'), 0) AS handed_over,
                   coalesce(sum(le.debit - le.credit) FILTER (WHERE j.txn_date <= :d), 0) AS closing
              FROM ledger_accounts a
              JOIN employees e ON e.id = a.employee_id
              LEFT JOIN ledger_entries le ON le.account_id = a.id
              LEFT JOIN ledger_journals j ON j.id = le.journal_id
             WHERE a.parent_code = '1010'
             GROUP BY e.id, e.public_id, e.employee_code, e.full_name, a.code
             ORDER BY e.employee_code
            """,
            p,
            (rs, i) -> {
              long id = rs.getLong("id");
              return new CashReconciliation.Row(
                  rs.getObject("public_id", UUID.class),
                  rs.getString("employee_code"),
                  rs.getString("full_name"),
                  rs.getString("code"),
                  money(rs.getBigDecimal("opening")),
                  money(rs.getBigDecimal("collected")),
                  money(rs.getBigDecimal("reversed")),
                  money(rs.getBigDecimal("handed_over")),
                  money(rs.getBigDecimal("closing")),
                  shortages.getOrDefault(id, Amounts.ZERO),
                  excesses.getOrDefault(id, Amounts.ZERO),
                  handoverCounts.getOrDefault(id, 0));
            });
    CashReconciliation.Row totals =
        new CashReconciliation.Row(
            null,
            null,
            "Total",
            null,
            sum(rows, CashReconciliation.Row::opening),
            sum(rows, CashReconciliation.Row::collected),
            sum(rows, CashReconciliation.Row::reversed),
            sum(rows, CashReconciliation.Row::handedOver),
            sum(rows, CashReconciliation.Row::closing),
            sum(rows, CashReconciliation.Row::shortage),
            sum(rows, CashReconciliation.Row::excess),
            rows.stream().mapToInt(CashReconciliation.Row::handovers).sum());
    return new CashReconciliation(date, rows, totals);
  }

  /** The caller's own cash-in-hand (E-01, E-13). */
  @Transactional(readOnly = true)
  public MyCashResponse mine(AuthenticatedUser me) {
    Optional<Employee> employee = employees.findByUserId(me.userId());
    Optional<CashAccounts.Account> account =
        employee.flatMap(e -> accounts.existingEmployeeCash(e.getId()));
    if (account.isEmpty()) {
      return new MyCashResponse(false, Amounts.ZERO, Amounts.ZERO, Amounts.ZERO, null, List.of());
    }
    long accountId = account.get().id();
    MapSqlParameterSource p =
        new MapSqlParameterSource("a", accountId)
            .addValue("d", time.today())
            .addValue("e", employee.get().getId());
    Map<String, Object> today =
        jdbc.queryForMap(
            """
            SELECT coalesce(sum(le.debit) FILTER (WHERE j.txn_type = 'COLLECTION'), 0) AS collected,
                   coalesce(sum(le.credit - le.debit)
                       FILTER (WHERE j.txn_type = 'CASH_HANDOVER'), 0) AS handed_over
              FROM ledger_entries le JOIN ledger_journals j ON j.id = le.journal_id
             WHERE le.account_id = :a AND j.txn_date = :d
            """,
            p);
    List<MyCashResponse.Handover> recent =
        jdbc.query(
            """
            SELECT movement_no, movement_date, amount, expected_amount, status
              FROM cash_movements
             WHERE employee_id = :e AND type = 'HANDOVER'
             ORDER BY movement_date DESC, id DESC
             LIMIT 10
            """,
            p,
            (rs, i) ->
                new MyCashResponse.Handover(
                    rs.getString("movement_no"),
                    rs.getObject("movement_date", LocalDate.class),
                    rs.getBigDecimal("amount"),
                    rs.getBigDecimal("expected_amount"),
                    rs.getString("status")));
    MyCashResponse.Discrepancy pending =
        jdbc
            .query(
                """
                SELECT d.kind, d.amount, m.movement_no, m.movement_date
                  FROM cash_discrepancies d JOIN cash_movements m ON m.id = d.movement_id
                 WHERE d.employee_id = :e AND d.status = 'PENDING'
                """,
                p,
                (rs, i) ->
                    new MyCashResponse.Discrepancy(
                        rs.getString("kind"),
                        rs.getBigDecimal("amount"),
                        rs.getString("movement_no"),
                        rs.getObject("movement_date", LocalDate.class)))
            .stream()
            .findFirst()
            .orElse(null);
    return new MyCashResponse(
        true,
        accounts.balance(accountId),
        money((BigDecimal) today.get("collected")),
        money((BigDecimal) today.get("handed_over")),
        pending,
        recent);
  }

  // ------------------------------------------------------------------ helpers

  static String orderBy(Pageable pageable) {
    if (pageable.getSort().isUnsorted()) {
      return " ORDER BY m.movement_date DESC, m.id DESC";
    }
    return " ORDER BY "
        + pageable.getSort().stream()
            .map(o -> o.getProperty() + (o.isAscending() ? " ASC" : " DESC"))
            .collect(Collectors.joining(", "))
        + ", m.id DESC";
  }

  private static BigDecimal money(BigDecimal value) {
    return value == null ? Amounts.ZERO : value.setScale(2);
  }

  private static BigDecimal sum(
      List<CashReconciliation.Row> rows,
      java.util.function.Function<CashReconciliation.Row, BigDecimal> field) {
    return rows.stream().map(field).reduce(Amounts.ZERO, BigDecimal::add);
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp t = rs.getTimestamp(column);
    return t == null ? null : t.toInstant();
  }

  static CashMovementResponse movement(ResultSet rs, int i) throws SQLException {
    UUID employeeId = rs.getObject("e_id", UUID.class);
    UUID discrepancyId = rs.getObject("d_id", UUID.class);
    return new CashMovementResponse(
        rs.getObject("public_id", UUID.class),
        rs.getString("movement_no"),
        rs.getString("type"),
        rs.getBigDecimal("amount"),
        rs.getObject("movement_date", LocalDate.class),
        rs.getString("f_code"),
        rs.getString("f_name"),
        rs.getString("t_code"),
        rs.getString("t_name"),
        employeeId == null
            ? null
            : new CashMovementResponse.Employee(
                employeeId, rs.getString("employee_code"), rs.getString("e_name")),
        rs.getBigDecimal("expected_amount"),
        rs.getBigDecimal("accepted_difference"),
        discrepancyId == null
            ? null
            : new CashMovementResponse.Discrepancy(
                discrepancyId,
                rs.getString("d_kind"),
                rs.getBigDecimal("d_amount"),
                rs.getString("d_status")),
        rs.getString("difference_reason"),
        rs.getString("reference_no"),
        rs.getString("notes"),
        rs.getString("status"),
        rs.getString("journal_no"),
        rs.getString("reversal_journal_no"),
        rs.getString("reversal_reason"),
        instant(rs, "reversed_at"),
        rs.getString("reversed_by_name"),
        rs.getString("created_by_name"),
        instant(rs, "created_at"));
  }
}
