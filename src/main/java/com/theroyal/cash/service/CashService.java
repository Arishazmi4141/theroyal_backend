package com.theroyal.cash.service;

import com.theroyal.accounting.dto.CashOrBank;
import com.theroyal.accounting.entity.AccountCodes;
import com.theroyal.accounting.service.CashAccounts;
import com.theroyal.accounting.service.LedgerPostingService;
import com.theroyal.accounting.service.MoneyEvents;
import com.theroyal.accounting.service.Posting;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.cash.dto.CapitalRequest;
import com.theroyal.cash.dto.CashMovementResponse;
import com.theroyal.cash.dto.HandoverPreview;
import com.theroyal.cash.dto.HandoverRequest;
import com.theroyal.cash.dto.TransferRequest;
import com.theroyal.collection.dto.ReasonRequest;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.ConflictException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.common.money.Rupees;
import com.theroyal.common.numbering.NumberSequenceService;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.employee.entity.Employee;
import com.theroyal.employee.repository.EmployeeRepository;
import com.theroyal.loan.calculation.Amounts;
import com.theroyal.loan.service.LoanOrigination;
import com.theroyal.notification.entity.NotificationType;
import com.theroyal.notification.service.NotificationService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Owner capital, drawings, cash ↔ bank transfers and employee cash handovers (spec §14, §16, A-24).
 * Each one is a {@code cash_movements} row with one journal (Dr destination / Cr source), posted
 * exactly once per idempotency key; mistakes are reversed with a reason, never deleted (BR-10).
 */
@Service
public class CashService {

  private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("dd-MM-yyyy");

  /** What a movement needs to be written. */
  private record Movement(
      CashMovementType type,
      BigDecimal amount,
      LocalDate date,
      CashAccounts.Account from,
      CashAccounts.Account to,
      Employee employee,
      BigDecimal expected,
      BigDecimal accepted,
      String differenceReason,
      String referenceNo,
      String notes,
      String narration,
      List<String> acknowledged,
      Map<String, Object> auditExtra) {}

  /** A movement as written: its row id and number. */
  private record Written(long id, String movementNo) {}

  /**
   * What a handover would do (Q-15): the collector's cash-in-hand, what was already accepted, the
   * difference it leaves and the pending discrepancy it supersedes.
   */
  private record HandoverPlan(
      Employee employee,
      CashAccounts.Account inHand,
      BigDecimal expected,
      BigDecimal accepted,
      BigDecimal amount,
      BigDecimal difference,
      Optional<CashDiscrepancyService.Pending> pending,
      Map<String, String> warnings) {

    BigDecimal shouldHandOver() {
      return expected.subtract(accepted);
    }

    String kind() {
      return difference.signum() > 0 ? "SHORTAGE" : difference.signum() < 0 ? "EXCESS" : null;
    }
  }

  private final JdbcTemplate jdbc;
  private final CashAccounts accounts;
  private final LedgerPostingService ledger;
  private final NumberSequenceService numbers;
  private final IdempotencyService idempotency;
  private final EmployeeRepository employees;
  private final CashQueryService queries;
  private final CashDiscrepancyService discrepancies;
  private final NotificationService notifications;
  private final AuditService audit;
  private final BusinessTime time;

  public CashService(
      JdbcTemplate jdbc,
      CashAccounts accounts,
      LedgerPostingService ledger,
      NumberSequenceService numbers,
      IdempotencyService idempotency,
      EmployeeRepository employees,
      CashQueryService queries,
      CashDiscrepancyService discrepancies,
      NotificationService notifications,
      AuditService audit,
      BusinessTime time) {
    this.jdbc = jdbc;
    this.accounts = accounts;
    this.ledger = ledger;
    this.numbers = numbers;
    this.idempotency = idempotency;
    this.employees = employees;
    this.queries = queries;
    this.discrepancies = discrepancies;
    this.notifications = notifications;
    this.audit = audit;
    this.time = time;
  }

  // ------------------------------------------------------------------ capital

  @Transactional
  public IdempotencyService.Result capitalIn(
      CapitalRequest r, UUID key, AuthenticatedUser me, ClientInfo client) {
    return idempotency.execute(
        me.userId(),
        key,
        "POST /api/v1/cash/capital-in",
        r,
        () -> {
          CashAccounts.Account into = accounts.byCode(r.account().accountCode());
          return post(
              new Movement(
                  CashMovementType.CAPITAL_IN,
                  amount(r.amount()),
                  MoneyEvents.date(r.date(), time.today(), "date"),
                  accounts.byCode(AccountCodes.OWNER_CAPITAL),
                  into,
                  null,
                  null,
                  null,
                  null,
                  Texts.clean(r.referenceNo()),
                  Texts.clean(r.notes()),
                  "Owner capital in (" + label(r.account()) + ")",
                  List.of(),
                  null),
              me,
              client);
        });
  }

  @Transactional
  public IdempotencyService.Result drawing(
      CapitalRequest r, UUID key, AuthenticatedUser me, ClientInfo client) {
    return idempotency.execute(
        me.userId(),
        key,
        "POST /api/v1/cash/drawings",
        r,
        () -> {
          CashAccounts.Account out = accounts.byCode(r.account().accountCode());
          BigDecimal amount = amount(r.amount());
          Map<String, String> warnings =
              MoneyEvents.balanceWarning(label(r.account()), accounts.balance(out.id()), amount);
          LoanOrigination.requireAcknowledged(warnings, r.acknowledgedWarnings());
          return post(
              new Movement(
                  CashMovementType.DRAWING,
                  amount,
                  MoneyEvents.date(r.date(), time.today(), "date"),
                  out,
                  accounts.byCode(AccountCodes.OWNER_DRAWINGS),
                  null,
                  null,
                  null,
                  null,
                  Texts.clean(r.referenceNo()),
                  Texts.clean(r.notes()),
                  "Owner drawing (" + label(r.account()) + ")",
                  List.copyOf(warnings.keySet()),
                  null),
              me,
              client);
        });
  }

  // ------------------------------------------------------------------ transfer

  @Transactional
  public IdempotencyService.Result transfer(
      TransferRequest r, UUID key, AuthenticatedUser me, ClientInfo client) {
    return idempotency.execute(
        me.userId(),
        key,
        "POST /api/v1/cash/transfers",
        r,
        () -> {
          if (r.from() == r.to()) {
            throw ValidationFailedException.of("to", "must differ from 'from'");
          }
          CashAccounts.Account from = accounts.byCode(r.from().accountCode());
          BigDecimal amount = amount(r.amount());
          Map<String, String> warnings =
              MoneyEvents.balanceWarning(label(r.from()), accounts.balance(from.id()), amount);
          LoanOrigination.requireAcknowledged(warnings, r.acknowledgedWarnings());
          return post(
              new Movement(
                  CashMovementType.TRANSFER,
                  amount,
                  MoneyEvents.date(r.date(), time.today(), "date"),
                  from,
                  accounts.byCode(r.to().accountCode()),
                  null,
                  null,
                  null,
                  null,
                  Texts.clean(r.referenceNo()),
                  Texts.clean(r.notes()),
                  "Transfer " + label(r.from()) + " → " + label(r.to()),
                  List.copyOf(warnings.keySet()),
                  null),
              me,
              client);
        });
  }

  // ------------------------------------------------------------------ handover

  /** What a handover of {@code amount} would record; nothing is saved (Q-15). */
  @Transactional(readOnly = true)
  public HandoverPreview previewHandover(UUID employeeId, BigDecimal amount) {
    HandoverPlan plan = planHandover(employeeId, amount(amount), false);
    return new HandoverPreview(
        new HandoverPreview.Employee(
            plan.employee().getPublicId(),
            plan.employee().getEmployeeCode(),
            plan.employee().getFullName()),
        plan.expected(),
        plan.accepted(),
        plan.shouldHandOver(),
        plan.amount(),
        plan.kind() == null
            ? null
            : new HandoverPreview.Difference(plan.kind(), plan.difference().abs()),
        plan.pending().map(p -> discrepancies.get(p.publicId())).orElse(null),
        plan.warnings().entrySet().stream()
            .map(w -> new HandoverPreview.Warning(w.getKey(), w.getValue()))
            .toList());
  }

  /**
   * A collector hands over cash (spec §16, Q-15). Exactly the amount handed over is posted; a
   * difference from what should be handed over (cash-in-hand minus accepted differences) becomes
   * the collector's pending discrepancy, replacing any earlier one. No income, expense or recovery
   * entry is created for a difference.
   */
  @Transactional
  public IdempotencyService.Result handover(
      HandoverRequest r, UUID key, AuthenticatedUser me, ClientInfo client) {
    return idempotency.execute(
        me.userId(),
        key,
        "POST /api/v1/cash/handovers",
        r,
        () -> {
          HandoverPlan plan = planHandover(r.employeeId(), amount(r.amount()), true);
          LoanOrigination.requireAcknowledged(plan.warnings(), r.acknowledgedWarnings());
          Employee employee = plan.employee();
          String kind = plan.kind();
          String reason = kind == null ? null : Texts.clean(r.differenceReason());
          CashOrBank to = r.to() == null ? CashOrBank.CASH : r.to();
          Map<String, Object> extra = new LinkedHashMap<>();
          extra.put("shouldHandOver", plan.shouldHandOver().toPlainString());
          extra.put("discrepancy", kind == null ? null : kind + " " + plan.difference().abs());
          extra.put("supersedes", plan.pending().map(p -> p.publicId().toString()).orElse(null));
          Written done =
              write(
                  new Movement(
                      CashMovementType.HANDOVER,
                      plan.amount(),
                      MoneyEvents.date(r.date(), time.today(), "date"),
                      plan.inHand(),
                      accounts.byCode(to.accountCode()),
                      employee,
                      plan.expected(),
                      plan.accepted(),
                      reason,
                      null,
                      Texts.clean(r.notes()),
                      "Cash handover from " + employee.getFullName() + " (" + label(to) + ")",
                      List.copyOf(plan.warnings().keySet()),
                      extra),
                  me,
                  client);
          plan.pending().ifPresent(p -> discrepancies.supersede(p, done.id(), me.userId()));
          if (kind != null) {
            discrepancies.record(
                done.id(), employee.getId(), kind, plan.difference().abs(), me.userId());
          }
          CashMovementResponse response = queries.get(done.movementNo());
          notifications.notifyUser(
              employee.getUser().getId(),
              NotificationType.SYSTEM,
              "Cash handover recorded: " + done.movementNo(),
              Rupees.format(plan.amount())
                  + " received on "
                  + response.date().format(DAY)
                  + handoverNote(plan),
              "/employee/profile");
          return response;
        });
  }

  private HandoverPlan planHandover(UUID employeeId, BigDecimal amount, boolean lock) {
    Employee employee =
        employees
            .findByPublicId(employeeId)
            .orElseThrow(() -> ValidationFailedException.of("employeeId", "not found"));
    CashAccounts.Account inHand =
        accounts
            .existingEmployeeCash(employee.getId())
            .orElseThrow(() ->
                new BusinessRuleException(
                    "NO_CASH_IN_HAND",
                    employee.getFullName()
                        + " has never held cash per the books; record their collections"
                        + " first"));
    if (lock) {
      accounts.lock(inHand.id());
    }
    BigDecimal expected = accounts.balance(inHand.id());
    BigDecimal accepted = discrepancies.accepted(employee.getId());
    BigDecimal should = expected.subtract(accepted);
    BigDecimal difference = should.subtract(amount);
    Map<String, String> warnings = new LinkedHashMap<>();
    if (difference.signum() > 0) {
      warnings.put(
          "HANDOVER_SHORTAGE",
          Rupees.format(difference)
              + " less than the "
              + Rupees.format(should)
              + " to be handed over; it is recorded as a pending shortage and stays in "
              + employee.getFullName()
              + "'s cash-in-hand");
    } else if (difference.signum() < 0) {
      warnings.put(
          "HANDOVER_EXCESS",
          Rupees.format(difference.negate())
              + " more than the "
              + Rupees.format(should.max(Amounts.ZERO))
              + " to be handed over per the books; it is recorded as a pending excess"
              + " (record any missing collection first)");
    }
    return new HandoverPlan(
        employee,
        inHand,
        expected,
        accepted,
        amount,
        difference,
        lock ? discrepancies.pending(employee.getId()) : pendingUnlocked(employee.getId()),
        warnings);
  }

  private Optional<CashDiscrepancyService.Pending> pendingUnlocked(long employeeId) {
    return jdbc
        .query(
            "SELECT id, public_id FROM cash_discrepancies"
                + " WHERE employee_id = ? AND status = 'PENDING'",
            (rs, i) ->
                new CashDiscrepancyService.Pending(
                    rs.getLong("id"), rs.getObject("public_id", UUID.class)),
            employeeId)
        .stream()
        .findFirst();
  }

  private static String handoverNote(HandoverPlan plan) {
    if (plan.kind() == null) {
      return plan.pending().isPresent() ? "; your earlier open difference is now settled." : ".";
    }
    return "; "
        + Rupees.format(plan.difference().abs())
        + (plan.difference().signum() > 0 ? " less" : " more")
        + " than expected, recorded as a pending "
        + plan.kind().toLowerCase()
        + " for the office to review.";
  }

  // ------------------------------------------------------------------ reversal

  /** Undoes a movement with a reason, dated today (like a collection reversal, D-66). */
  @Transactional
  public IdempotencyService.Result reverse(
      String movementNo, ReasonRequest body, UUID key, AuthenticatedUser me, ClientInfo client) {
    String reason = Texts.clean(body.reason());
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("movementNo", movementNo);
    request.put("reason", reason);
    return idempotency.execute(
        me.userId(),
        key,
        "POST /api/v1/cash/movements/{movementNo}/reverse",
        request,
        () -> doReverse(movementNo, reason, me, client));
  }

  private CashMovementResponse doReverse(
      String movementNo, String reason, AuthenticatedUser me, ClientInfo client) {
    Map<String, Object> m =
        jdbc
            .queryForList(
                "SELECT id, type, amount, status, from_account_id, to_account_id, employee_id"
                    + " FROM cash_movements WHERE movement_no = ? FOR UPDATE",
                movementNo)
            .stream()
            .findFirst()
            .orElseThrow(() -> new NotFoundException("Cash movement"));
    if (!"POSTED".equals(m.get("status"))) {
      throw new ConflictException(
          "MOVEMENT_ALREADY_REVERSED", "Cash movement " + movementNo + " is already reversed");
    }
    long id = ((Number) m.get("id")).longValue();
    CashMovementType type = CashMovementType.valueOf((String) m.get("type"));
    BigDecimal amount = (BigDecimal) m.get("amount");
    CashAccounts.Account from = accounts.byId(((Number) m.get("from_account_id")).longValue());
    CashAccounts.Account to = accounts.byId(((Number) m.get("to_account_id")).longValue());
    Long original =
        jdbc.queryForObject(
            "SELECT id FROM ledger_journals"
                + " WHERE cash_movement_id = ? AND reversal_of_journal_id IS NULL",
            Long.class,
            id);
    LedgerPostingService.Posted journal =
        ledger.post(
            Posting.builder(
                    type.journalType(), time.today(), "Reversal of " + movementNo + ": " + reason)
                .cashMovement(id)
                .reversalOf(original)
                .actor(me.userId())
                .debit(from.code(), null, amount)
                .credit(to.code(), null, amount)
                .build());
    jdbc.update(
        "UPDATE cash_movements SET status = 'REVERSED', reversal_reason = ?, reversed_by = ?,"
            + " reversed_at = ? WHERE id = ?",
        reason,
        me.userId(),
        java.sql.Timestamp.from(time.now()),
        id);
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("type", type.name());
    details.put("amount", amount.toPlainString());
    details.put("reason", reason);
    details.put("journalNo", journal.journalNo());
    audit.record(
        AuditEntry.of(AuditAction.CASH_MOVEMENT_REVERSED)
            .actor(me.userId(), me.role())
            .entity("CASH_MOVEMENT", movementNo)
            .after(details)
            .client(client)
            .build());
    if (type == CashMovementType.HANDOVER) {
      discrepancies.cancelFor(id, reason, me.userId());
      Employee employee =
          employees.findById(((Number) m.get("employee_id")).longValue()).orElseThrow();
      notifications.notifyUser(
          employee.getUser().getId(),
          NotificationType.SYSTEM,
          "Cash handover reversed: " + movementNo,
          Rupees.format(amount) + " is back in your cash-in-hand. Reason: " + reason,
          "/employee/profile");
    }
    return queries.get(movementNo);
  }

  // ------------------------------------------------------------------ helpers

  private CashMovementResponse post(Movement m, AuthenticatedUser me, ClientInfo client) {
    return queries.get(write(m, me, client).movementNo());
  }

  private Written write(Movement m, AuthenticatedUser me, ClientInfo client) {
    String no =
        numbers.nextInPeriod(
            NumberSequenceService.CASH_MOVEMENT, Integer.toString(m.date().getYear()));
    Long id =
        jdbc.queryForObject(
            """
            INSERT INTO cash_movements (movement_no, type, amount, movement_date, from_account_id,
                                        to_account_id, employee_id, expected_amount,
                                        accepted_difference, difference_reason, reference_no,
                                        notes, created_by)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            RETURNING id
            """,
            Long.class,
            no,
            m.type().name(),
            m.amount(),
            m.date(),
            m.from().id(),
            m.to().id(),
            m.employee() == null ? null : m.employee().getId(),
            m.expected(),
            m.accepted(),
            m.differenceReason(),
            m.referenceNo(),
            m.notes(),
            me.userId());
    LedgerPostingService.Posted journal =
        ledger.post(
            Posting.builder(m.type().journalType(), m.date(), m.narration() + " — " + no)
                .cashMovement(id)
                .actor(me.userId())
                .debit(m.to().code(), null, m.amount())
                .credit(m.from().code(), null, m.amount())
                .build());
    Map<String, Object> details = new LinkedHashMap<>();
    details.put("type", m.type().name());
    details.put("amount", m.amount().toPlainString());
    details.put("date", m.date().toString());
    details.put("from", m.from().code());
    details.put("to", m.to().code());
    if (m.employee() != null) {
      details.put("employeeCode", m.employee().getEmployeeCode());
      details.put("expectedAmount", m.expected().toPlainString());
      details.put("acceptedDifference", m.accepted().toPlainString());
      details.put("differenceReason", m.differenceReason());
    }
    if (m.auditExtra() != null) {
      details.putAll(m.auditExtra());
    }
    details.put("journalNo", journal.journalNo());
    details.put("acknowledgedWarnings", m.acknowledged());
    audit.record(
        AuditEntry.of(AuditAction.CASH_MOVEMENT_POSTED)
            .actor(me.userId(), me.role())
            .entity("CASH_MOVEMENT", no)
            .after(details)
            .client(client)
            .build());
    return new Written(id, no);
  }

  private static BigDecimal amount(BigDecimal value) {
    return value.setScale(2);
  }

  private static String label(CashOrBank where) {
    return where == CashOrBank.CASH ? "business cash" : "bank / UPI";
  }
}
