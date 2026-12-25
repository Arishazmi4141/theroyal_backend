package com.theroyal.accounting.service;

import com.theroyal.accounting.dto.AccountStatement;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.loan.calculation.Amounts;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Account statements: opening balance, the period's lines with running balance, closing. */
@Service
public class LedgerStatementService {

  private final NamedParameterJdbcTemplate jdbc;

  public LedgerStatementService(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @Transactional(readOnly = true)
  public AccountStatement statement(String code, LocalDate from, LocalDate to, Pageable page) {
    Map<String, Object> account =
        jdbc
            .queryForList(
                "SELECT code, name, type, is_header FROM ledger_accounts WHERE code = :code",
                new MapSqlParameterSource("code", code))
            .stream()
            .findFirst()
            .orElseThrow(() -> new NotFoundException("Ledger account"));
    String type = (String) account.get("type");
    BigDecimal sign =
        "ASSET".equals(type) || "EXPENSE".equals(type) ? BigDecimal.ONE : BigDecimal.ONE.negate();
    MapSqlParameterSource p =
        new MapSqlParameterSource("code", code)
            .addValue("from", from)
            .addValue("to", to)
            .addValue("limit", page.getPageSize())
            .addValue("offset", page.getOffset());
    String accounts =
        "le.account_id IN (SELECT id FROM ledger_accounts WHERE code = :code OR parent_code = :code)";
    Map<String, Object> totals =
        jdbc.queryForMap(
            "SELECT coalesce(sum(le.debit - le.credit) FILTER (WHERE j.txn_date < :from), 0) AS opening,"
                + " coalesce(sum(le.debit) FILTER (WHERE j.txn_date BETWEEN :from AND :to), 0) AS d,"
                + " coalesce(sum(le.credit) FILTER (WHERE j.txn_date BETWEEN :from AND :to), 0) AS c,"
                + " count(*) FILTER (WHERE j.txn_date BETWEEN :from AND :to) AS n"
                + " FROM ledger_entries le JOIN ledger_journals j ON j.id = le.journal_id"
                + " WHERE "
                + accounts
                + " AND j.txn_date <= :to",
            p);
    BigDecimal opening = money((BigDecimal) totals.get("opening"));
    BigDecimal debit = money((BigDecimal) totals.get("d"));
    BigDecimal credit = money((BigDecimal) totals.get("c"));
    List<AccountStatement.Line> lines =
        jdbc.query(
            "SELECT * FROM (SELECT j.txn_date, j.journal_no, j.txn_type, j.narration,"
                + " a.code AS account_code, l.loan_number, le.debit, le.credit, j.id AS jid,"
                + " le.id AS eid, sum(le.debit - le.credit)"
                + " OVER (ORDER BY j.txn_date, j.id, le.id) AS running"
                + " FROM ledger_entries le JOIN ledger_journals j ON j.id = le.journal_id"
                + " JOIN ledger_accounts a ON a.id = le.account_id"
                + " LEFT JOIN loan_accounts l ON l.id = le.loan_id"
                + " WHERE "
                + accounts
                + " AND j.txn_date BETWEEN :from AND :to) s"
                + " ORDER BY txn_date, jid, eid LIMIT :limit OFFSET :offset",
            p,
            (rs, i) ->
                new AccountStatement.Line(
                    rs.getObject("txn_date", LocalDate.class),
                    rs.getString("journal_no"),
                    rs.getString("txn_type"),
                    rs.getString("narration"),
                    rs.getString("account_code"),
                    rs.getString("loan_number"),
                    rs.getBigDecimal("debit"),
                    rs.getBigDecimal("credit"),
                    money(opening.add(rs.getBigDecimal("running")).multiply(sign))));
    return new AccountStatement(
        (String) account.get("code"),
        (String) account.get("name"),
        type,
        (Boolean) account.get("is_header"),
        from,
        to,
        money(opening.multiply(sign)),
        debit,
        credit,
        money(opening.add(debit).subtract(credit).multiply(sign)),
        page.getPageNumber(),
        page.getPageSize(),
        ((Number) totals.get("n")).longValue(),
        lines);
  }

  private static BigDecimal money(BigDecimal value) {
    return value == null ? Amounts.ZERO : value.setScale(2);
  }
}
