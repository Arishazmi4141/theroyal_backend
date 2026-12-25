package com.theroyal.expense.service;

import com.theroyal.accounting.entity.JournalType;
import com.theroyal.accounting.service.CashAccounts;
import com.theroyal.accounting.service.LedgerPostingService;
import com.theroyal.accounting.service.MoneyEvents;
import com.theroyal.accounting.service.Posting;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.collection.dto.ReasonRequest;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.ConflictException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.common.numbering.NumberSequenceService;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.expense.dto.ExpenseRequest;
import com.theroyal.expense.dto.ExpenseResponse;
import com.theroyal.loan.service.LoanOrigination;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Business expenses (A-22, spec §14): Dr the category's account / Cr business cash or bank. An
 * expense is never edited or deleted; a mistake is reversed with a reason (BR-10).
 */
@Service
public class ExpenseService {

  private final JdbcTemplate jdbc;
  private final CashAccounts accounts;
  private final LedgerPostingService ledger;
  private final NumberSequenceService numbers;
  private final IdempotencyService idempotency;
  private final ExpenseQueryService queries;
  private final AuditService audit;
  private final BusinessTime time;

  public ExpenseService(
      JdbcTemplate jdbc,
      CashAccounts accounts,
      LedgerPostingService ledger,
      NumberSequenceService numbers,
      IdempotencyService idempotency,
      ExpenseQueryService queries,
      AuditService audit,
      BusinessTime time) {
    this.jdbc = jdbc;
    this.accounts = accounts;
    this.ledger = ledger;
    this.numbers = numbers;
    this.idempotency = idempotency;
    this.queries = queries;
    this.audit = audit;
    this.time = time;
  }

  @Transactional
  public IdempotencyService.Result create(
      ExpenseRequest r, UUID key, AuthenticatedUser me, ClientInfo client) {
    return idempotency.execute(
        me.userId(), key, "POST /api/v1/expenses", r, () -> doCreate(r, me, client));
  }

  private ExpenseResponse doCreate(ExpenseRequest r, AuthenticatedUser me, ClientInfo client) {
    Map<String, Object> category =
        jdbc
            .queryForList(
                "SELECT id, name, status, ledger_account_id FROM expense_categories"
                    + " WHERE public_id = ?",
                r.categoryId())
            .stream()
            .findFirst()
            .orElseThrow(() -> ValidationFailedException.of("categoryId", "not found"));
    if (!"ACTIVE".equals(category.get("status"))) {
      throw new BusinessRuleException(
          "CATEGORY_INACTIVE", "Expense category '" + category.get("name") + "' is inactive");
    }
    LocalDate date = MoneyEvents.date(r.expenseDate(), time.today(), "expenseDate");
    BigDecimal amount = r.amount().setScale(2);
    CashAccounts.Account paidFrom = accounts.byCode(r.paidFrom().accountCode());
    CashAccounts.Account expense =
        accounts.byId(((Number) category.get("ledger_account_id")).longValue());
    Map<String, String> warnings =
        MoneyEvents.balanceWarning(
            r.paidFrom().name().equals("CASH") ? "Business cash" : "Bank / UPI",
            accounts.balance(paidFrom.id()),
            amount);
    LoanOrigination.requireAcknowledged(warnings, r.acknowledgedWarnings());
    String payee = Texts.clean(r.payee());
    String no =
        numbers.nextInPeriod(NumberSequenceService.EXPENSE, Integer.toString(date.getYear()));
    Long id =
        jdbc.queryForObject(
            """
            INSERT INTO expenses (expense_no, category_id, amount, expense_date,
                                  paid_from_account_id, payee, notes, created_by)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            RETURNING id
            """,
            Long.class,
            no,
            category.get("id"),
            amount,
            date,
            paidFrom.id(),
            payee,
            Texts.cleanMultiline(r.notes()),
            me.userId());
    LedgerPostingService.Posted journal =
        ledger.post(
            Posting.builder(
                    JournalType.EXPENSE,
                    date,
                    "Expense "
                        + no
                        + ": "
                        + category.get("name")
                        + (payee == null ? "" : " — " + payee))
                .expense(id)
                .actor(me.userId())
                .debit(expense.code(), null, amount)
                .credit(paidFrom.code(), null, amount)
                .build());
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("category", category.get("name"));
    details.put("amount", amount.toPlainString());
    details.put("expenseDate", date.toString());
    details.put("paidFrom", r.paidFrom().name());
    details.put("payee", payee);
    details.put("journalNo", journal.journalNo());
    details.put("acknowledgedWarnings", List.copyOf(warnings.keySet()));
    audit.record(
        AuditEntry.of(AuditAction.EXPENSE_POSTED)
            .actor(me.userId(), me.role())
            .entity("EXPENSE", no)
            .after(details)
            .client(client)
            .build());
    return queries.get(no);
  }

  /** Undoes an expense with a reason, dated today. */
  @Transactional
  public IdempotencyService.Result reverse(
      String expenseNo, ReasonRequest body, UUID key, AuthenticatedUser me, ClientInfo client) {
    String reason = Texts.clean(body.reason());
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("expenseNo", expenseNo);
    request.put("reason", reason);
    return idempotency.execute(
        me.userId(),
        key,
        "POST /api/v1/expenses/{expenseNo}/reverse",
        request,
        () -> doReverse(expenseNo, reason, me, client));
  }

  private ExpenseResponse doReverse(
      String expenseNo, String reason, AuthenticatedUser me, ClientInfo client) {
    Map<String, Object> x =
        jdbc
            .queryForList(
                "SELECT x.id, x.amount, x.status, x.paid_from_account_id, c.ledger_account_id"
                    + " FROM expenses x JOIN expense_categories c ON c.id = x.category_id"
                    + " WHERE x.expense_no = ? FOR UPDATE OF x",
                expenseNo)
            .stream()
            .findFirst()
            .orElseThrow(() -> new NotFoundException("Expense"));
    if (!"POSTED".equals(x.get("status"))) {
      throw new ConflictException(
          "EXPENSE_ALREADY_REVERSED", "Expense " + expenseNo + " is already reversed");
    }
    long id = ((Number) x.get("id")).longValue();
    BigDecimal amount = (BigDecimal) x.get("amount");
    CashAccounts.Account paidFrom =
        accounts.byId(((Number) x.get("paid_from_account_id")).longValue());
    CashAccounts.Account expense = accounts.byId(((Number) x.get("ledger_account_id")).longValue());
    Long original =
        jdbc.queryForObject(
            "SELECT id FROM ledger_journals WHERE expense_id = ? AND txn_type = 'EXPENSE'",
            Long.class,
            id);
    LedgerPostingService.Posted journal =
        ledger.post(
            Posting.builder(
                    JournalType.EXPENSE_REVERSAL,
                    time.today(),
                    "Reversal of " + expenseNo + ": " + reason)
                .expense(id)
                .reversalOf(original)
                .actor(me.userId())
                .debit(paidFrom.code(), null, amount)
                .credit(expense.code(), null, amount)
                .build());
    jdbc.update(
        "UPDATE expenses SET status = 'REVERSED', reversal_reason = ?, reversed_by = ?,"
            + " reversed_at = ? WHERE id = ?",
        reason,
        me.userId(),
        Timestamp.from(time.now()),
        id);
    audit.record(
        AuditEntry.of(AuditAction.EXPENSE_REVERSED)
            .actor(me.userId(), me.role())
            .entity("EXPENSE", expenseNo)
            .after(
                Map.of(
                    "amount", amount.toPlainString(),
                    "reason", reason,
                    "journalNo", journal.journalNo()))
            .client(client)
            .build());
    return queries.get(expenseNo);
  }
}
