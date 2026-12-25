package com.theroyal.expense.service;

import com.theroyal.accounting.dto.CashOrBank;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.text.Texts;
import com.theroyal.expense.dto.ExpenseResponse;
import com.theroyal.expense.dto.ExpenseSummary;
import com.theroyal.loan.calculation.Amounts;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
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

/** Expense lists, details and period summaries (A-22). */
@Service
public class ExpenseQueryService {

  /** List filters; all optional. {@code q} searches number, payee and notes. */
  public record Filter(
      LocalDate from,
      LocalDate to,
      UUID categoryId,
      CashOrBank paidFrom,
      String status,
      String q) {}

  /** API sort name → SQL column. */
  public static final Map<String, String> SORTS =
      Map.of("date", "x.expense_date", "amount", "x.amount", "createdAt", "x.created_at");

  private static final String SELECT =
      """
      SELECT x.public_id, x.expense_no, c.public_id AS c_id, c.name AS c_name, ca.code AS c_code,
             x.amount, x.expense_date, pa.code AS paid_code, x.payee, x.notes, x.status,
             (SELECT j.journal_no FROM ledger_journals j
               WHERE j.expense_id = x.id AND j.txn_type = 'EXPENSE') AS journal_no,
             (SELECT j.journal_no FROM ledger_journals j
               WHERE j.expense_id = x.id AND j.txn_type = 'EXPENSE_REVERSAL') AS reversal_journal_no,
             x.reversal_reason, x.reversed_at, ru.full_name AS reversed_by_name,
             cu.full_name AS created_by_name, x.created_at
        FROM expenses x
        JOIN expense_categories c ON c.id = x.category_id
        JOIN ledger_accounts ca ON ca.id = c.ledger_account_id
        JOIN ledger_accounts pa ON pa.id = x.paid_from_account_id
        JOIN users cu ON cu.id = x.created_by
        LEFT JOIN users ru ON ru.id = x.reversed_by
      """;

  private final NamedParameterJdbcTemplate jdbc;

  public ExpenseQueryService(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(readOnly = true)
  public ExpenseResponse get(String expenseNo) {
    return jdbc
        .query(
            SELECT + " WHERE x.expense_no = :no",
            new MapSqlParameterSource("no", expenseNo),
            ExpenseQueryService::expense)
        .stream()
        .findFirst()
        .orElseThrow(() -> new NotFoundException("Expense"));
  }

  @Transactional(readOnly = true)
  public Page<ExpenseResponse> list(Filter f, Pageable pageable) {
    StringBuilder where = new StringBuilder(" WHERE true");
    MapSqlParameterSource p = new MapSqlParameterSource();
    if (f.from() != null) {
      where.append(" AND x.expense_date >= :from");
      p.addValue("from", f.from());
    }
    if (f.to() != null) {
      where.append(" AND x.expense_date <= :to");
      p.addValue("to", f.to());
    }
    if (f.categoryId() != null) {
      where.append(" AND c.public_id = :category");
      p.addValue("category", f.categoryId());
    }
    if (f.paidFrom() != null) {
      where.append(" AND pa.code = :paid");
      p.addValue("paid", f.paidFrom().accountCode());
    }
    if (f.status() != null) {
      where.append(" AND x.status = :status");
      p.addValue("status", f.status());
    }
    String q = Texts.clean(f.q());
    if (q != null) {
      where.append(
          " AND (x.expense_no ILIKE :q OR x.payee ILIKE :q OR x.notes ILIKE :q"
              + " OR c.name ILIKE :q)");
      p.addValue("q", Texts.likeContains(q));
    }
    Long total =
        jdbc.queryForObject(
            "SELECT count(*) FROM expenses x JOIN expense_categories c ON c.id = x.category_id"
                + " JOIN ledger_accounts pa ON pa.id = x.paid_from_account_id"
                + where,
            p,
            Long.class);
    p.addValue("limit", pageable.getPageSize());
    p.addValue("offset", pageable.getOffset());
    List<ExpenseResponse> rows =
        jdbc.query(
            SELECT + where + orderBy(pageable) + " LIMIT :limit OFFSET :offset",
            p,
            ExpenseQueryService::expense);
    return new PageImpl<>(rows, pageable, total == null ? 0 : total);
  }

  /** Posted expenses from {@code from} to {@code to}, and the same number of days before. */
  @Transactional(readOnly = true)
  public ExpenseSummary summary(LocalDate from, LocalDate to) {
    long days = ChronoUnit.DAYS.between(from, to) + 1;
    LocalDate previousTo = from.minusDays(1);
    LocalDate previousFrom = previousTo.minusDays(days - 1);
    MapSqlParameterSource p =
        new MapSqlParameterSource("from", from)
            .addValue("to", to)
            .addValue("pfrom", previousFrom)
            .addValue("pto", previousTo);
    List<ExpenseSummary.ByCategory> byCategory =
        jdbc.query(
            """
            SELECT c.public_id, c.name, sum(x.amount) AS total, count(*) AS n
              FROM expenses x JOIN expense_categories c ON c.id = x.category_id
             WHERE x.status = 'POSTED' AND x.expense_date BETWEEN :from AND :to
             GROUP BY c.public_id, c.name
             ORDER BY total DESC, c.name
            """,
            p,
            (rs, i) ->
                new ExpenseSummary.ByCategory(
                    rs.getObject("public_id", UUID.class),
                    rs.getString("name"),
                    money(rs.getBigDecimal("total")),
                    rs.getLong("n")));
    BigDecimal previous =
        jdbc.queryForObject(
            "SELECT coalesce(sum(amount), 0) FROM expenses"
                + " WHERE status = 'POSTED' AND expense_date BETWEEN :pfrom AND :pto",
            p,
            BigDecimal.class);
    return new ExpenseSummary(
        from,
        to,
        byCategory.stream()
            .map(ExpenseSummary.ByCategory::total)
            .reduce(Amounts.ZERO, BigDecimal::add),
        byCategory.stream().mapToLong(ExpenseSummary.ByCategory::count).sum(),
        byCategory,
        previousFrom,
        previousTo,
        money(previous));
  }

  // ------------------------------------------------------------------ helpers

  static String orderBy(Pageable pageable) {
    if (pageable.getSort().isUnsorted()) {
      return " ORDER BY x.expense_date DESC, x.id DESC";
    }
    return " ORDER BY "
        + pageable.getSort().stream()
            .map(o -> o.getProperty() + (o.isAscending() ? " ASC" : " DESC"))
            .collect(Collectors.joining(", "))
        + ", x.id DESC";
  }

  private static BigDecimal money(BigDecimal value) {
    return value == null ? Amounts.ZERO : value.setScale(2);
  }

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp t = rs.getTimestamp(column);
    return t == null ? null : t.toInstant();
  }

  static ExpenseResponse expense(ResultSet rs, int i) throws SQLException {
    return new ExpenseResponse(
        rs.getObject("public_id", UUID.class),
        rs.getString("expense_no"),
        new ExpenseResponse.Category(
            rs.getObject("c_id", UUID.class), rs.getString("c_name"), rs.getString("c_code")),
        rs.getBigDecimal("amount"),
        rs.getObject("expense_date", LocalDate.class),
        CashOrBank.ofAccountCode(rs.getString("paid_code")).name(),
        rs.getString("payee"),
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
