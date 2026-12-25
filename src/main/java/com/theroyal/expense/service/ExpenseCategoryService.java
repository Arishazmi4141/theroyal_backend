package com.theroyal.expense.service;

import com.theroyal.accounting.entity.AccountCodes;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.common.error.ConflictException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.numbering.NumberSequenceService;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.expense.dto.ExpenseCategoryRequest;
import com.theroyal.expense.dto.ExpenseCategoryResponse;
import com.theroyal.expense.dto.UpdateExpenseCategoryRequest;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import java.sql.Timestamp;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Expense categories (A-29 tab 5) [PROVISIONAL Q-17]. Each category has its own ledger account
 * under 5000, created with it and never changed, so past expenses keep their place in the books.
 * Categories are deactivated, never deleted.
 */
@Service
public class ExpenseCategoryService {

  private static final String SELECT =
      """
      SELECT c.public_id, c.name, a.code, c.status, c.version,
             (SELECT count(*) FROM expenses x WHERE x.category_id = c.id) AS expenses
        FROM expense_categories c JOIN ledger_accounts a ON a.id = c.ledger_account_id
      """;

  private final JdbcTemplate jdbc;
  private final NumberSequenceService numbers;
  private final AuditService audit;
  private final BusinessTime time;

  public ExpenseCategoryService(
      JdbcTemplate jdbc, NumberSequenceService numbers, AuditService audit, BusinessTime time) {
    this.jdbc = jdbc;
    this.numbers = numbers;
    this.audit = audit;
    this.time = time;
  }

  @Transactional(readOnly = true)
  public List<ExpenseCategoryResponse> list(String status) {
    if (status == null) {
      return jdbc.query(SELECT + " ORDER BY lower(c.name)", (rs, i) -> row(rs));
    }
    return jdbc.query(
        SELECT + " WHERE c.status = ? ORDER BY lower(c.name)", (rs, i) -> row(rs), status);
  }

  @Transactional(readOnly = true)
  public ExpenseCategoryResponse get(UUID id) {
    return jdbc.query(SELECT + " WHERE c.public_id = ?", (rs, i) -> row(rs), id).stream()
        .findFirst()
        .orElseThrow(() -> new NotFoundException("Expense category"));
  }

  @Transactional
  public ExpenseCategoryResponse create(
      ExpenseCategoryRequest r, AuthenticatedUser me, ClientInfo client) {
    String name = name(r.name());
    requireUnique(name, null);
    String code = numbers.next(NumberSequenceService.EXPENSE_ACCOUNT);
    Long accountId =
        jdbc.queryForObject(
            """
            INSERT INTO ledger_accounts (code, name, type, parent_code, is_header, is_system)
            VALUES (?, ?, 'EXPENSE', ?, false, false)
            RETURNING id
            """,
            Long.class,
            code,
            accountName(name),
            AccountCodes.OPERATING_EXPENSES);
    UUID id;
    try {
      id =
          jdbc.queryForObject(
              """
              INSERT INTO expense_categories (name, ledger_account_id, created_by, updated_by)
              VALUES (?, ?, ?, ?)
              RETURNING public_id
              """,
              UUID.class,
              name,
              accountId,
              me.userId(),
              me.userId());
    } catch (DuplicateKeyException e) {
      throw exists(name);
    }
    audit.record(
        AuditEntry.of(AuditAction.EXPENSE_CATEGORY_CREATED)
            .actor(me.userId(), me.role())
            .entity("EXPENSE_CATEGORY", id.toString())
            .after(Map.of("name", name, "accountCode", code))
            .client(client)
            .build());
    return get(id);
  }

  @Transactional
  public ExpenseCategoryResponse update(
      UUID id, UpdateExpenseCategoryRequest r, AuthenticatedUser me, ClientInfo client) {
    Map<String, Object> current = lock(id);
    long version = ((Number) current.get("version")).longValue();
    if (r.version() != version) {
      throw new ConflictException(
          "VERSION_CONFLICT", "This category was changed by someone else. Reload and try again.");
    }
    String name = name(r.name());
    long rowId = ((Number) current.get("id")).longValue();
    requireUnique(name, rowId);
    try {
      jdbc.update(
          "UPDATE expense_categories SET name = ?, version = version + 1, updated_by = ?,"
              + " updated_at = ? WHERE id = ?",
          name,
          me.userId(),
          Timestamp.from(time.now()),
          rowId);
    } catch (DuplicateKeyException e) {
      throw exists(name);
    }
    jdbc.update(
        "UPDATE ledger_accounts SET name = ? WHERE id = ?",
        accountName(name),
        current.get("ledger_account_id"));
    audit.record(
        AuditEntry.of(AuditAction.EXPENSE_CATEGORY_UPDATED)
            .actor(me.userId(), me.role())
            .entity("EXPENSE_CATEGORY", id.toString())
            .before(Map.of("name", current.get("name")))
            .after(Map.of("name", name))
            .client(client)
            .build());
    return get(id);
  }

  @Transactional
  public ExpenseCategoryResponse setActive(
      UUID id, boolean active, AuthenticatedUser me, ClientInfo client) {
    Map<String, Object> current = lock(id);
    String status = active ? "ACTIVE" : "INACTIVE";
    if (!status.equals(current.get("status"))) {
      jdbc.update(
          "UPDATE expense_categories SET status = ?, version = version + 1, updated_by = ?,"
              + " updated_at = ? WHERE id = ?",
          status,
          me.userId(),
          Timestamp.from(time.now()),
          current.get("id"));
      audit.record(
          AuditEntry.of(
                  active
                      ? AuditAction.EXPENSE_CATEGORY_ACTIVATED
                      : AuditAction.EXPENSE_CATEGORY_DEACTIVATED)
              .actor(me.userId(), me.role())
              .entity("EXPENSE_CATEGORY", id.toString())
              .after(Map.of("name", current.get("name"), "status", status))
              .client(client)
              .build());
    }
    return get(id);
  }

  // ------------------------------------------------------------------ helpers

  private Map<String, Object> lock(UUID id) {
    return jdbc
        .queryForList(
            "SELECT id, name, status, version, ledger_account_id FROM expense_categories"
                + " WHERE public_id = ? FOR UPDATE",
            id)
        .stream()
        .findFirst()
        .orElseThrow(() -> new NotFoundException("Expense category"));
  }

  private void requireUnique(String name, Long exceptId) {
    Long other =
        jdbc
            .queryForList(
                "SELECT id FROM expense_categories WHERE lower(name) = lower(?)", Long.class, name)
            .stream()
            .filter(id -> !id.equals(exceptId))
            .findFirst()
            .orElse(null);
    if (other != null) {
      throw exists(name);
    }
  }

  private static String name(String value) {
    String name = Texts.clean(value);
    if (name == null) {
      throw ValidationFailedException.of("name", "must not be blank");
    }
    return name;
  }

  private static String accountName(String name) {
    return "Expense — " + name;
  }

  private static ConflictException exists(String name) {
    return new ConflictException(
        "CATEGORY_EXISTS", "An expense category named '" + name + "' already exists");
  }

  private static ExpenseCategoryResponse row(java.sql.ResultSet rs) throws java.sql.SQLException {
    return new ExpenseCategoryResponse(
        rs.getObject("public_id", UUID.class),
        rs.getString("name"),
        rs.getString("code"),
        rs.getString("status"),
        rs.getLong("expenses"),
        rs.getLong("version"));
  }
}
