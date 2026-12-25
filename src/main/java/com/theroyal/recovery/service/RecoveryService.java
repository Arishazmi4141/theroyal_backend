package com.theroyal.recovery.service;

import com.theroyal.accounting.entity.AccountCodes;
import com.theroyal.accounting.entity.JournalType;
import com.theroyal.accounting.service.CashAccounts;
import com.theroyal.accounting.service.LedgerPostingService;
import com.theroyal.accounting.service.Posting;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.collection.dto.ReasonRequest;
import com.theroyal.collection.entity.PaymentMethod;
import com.theroyal.collection.service.CollectionService;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.ConflictException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.common.money.Rupees;
import com.theroyal.common.numbering.NumberSequenceService;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.entity.LoanStatus;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.service.LoanOrigination;
import com.theroyal.loan.service.LoanPermissions;
import com.theroyal.recovery.dto.LoanRecoveries;
import com.theroyal.recovery.dto.RecoveryRequest;
import com.theroyal.recovery.dto.RecoveryResponse;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Recovery after write-off (spec §12, CLAUDE.md §5.6), admin only. Money received on a WRITTEN_OFF
 * loan is income: Dr 1000 Cash — Business (CASH) or 1100 Bank / UPI (any other method) / Cr 4200
 * Recovery after write-off, with the loan on the income line. The loan stays WRITTEN_OFF and no
 * installment changes. Each recovery has a receipt from the collection receipt series. A recovery
 * is never edited; a mistake is reversed with a reason, dated today (BR-10).
 */
@Service
public class RecoveryService {

  public static final String ENDPOINT = "POST /api/v1/loans/{loanNumber}/recoveries";
  public static final String REVERSE_ENDPOINT = "POST /api/v1/recoveries/{receiptNumber}/reverse";

  private static final ZoneId IST = ZoneId.of("Asia/Kolkata");
  private static final DateTimeFormatter DISPLAY_DATE = DateTimeFormatter.ofPattern("dd-MM-yyyy");

  private final JdbcTemplate jdbc;
  private final LoanAccountRepository loans;
  private final CashAccounts accounts;
  private final LedgerPostingService ledger;
  private final NumberSequenceService numbers;
  private final IdempotencyService idempotency;
  private final RecoveryQueryService queries;
  private final AuditService audit;
  private final BusinessTime time;

  public RecoveryService(
      JdbcTemplate jdbc,
      LoanAccountRepository loans,
      CashAccounts accounts,
      LedgerPostingService ledger,
      NumberSequenceService numbers,
      IdempotencyService idempotency,
      RecoveryQueryService queries,
      AuditService audit,
      BusinessTime time) {
    this.jdbc = jdbc;
    this.loans = loans;
    this.accounts = accounts;
    this.ledger = ledger;
    this.numbers = numbers;
    this.idempotency = idempotency;
    this.queries = queries;
    this.audit = audit;
    this.time = time;
  }

  // ------------------------------------------------------------------ reads

  /** What was written off and what has been recovered since. */
  @Transactional(readOnly = true)
  public LoanRecoveries ofLoan(String loanNumber, AuthenticatedUser me) {
    LoanAccount loan =
        loans.findByLoanNumber(loanNumber).orElseThrow(() -> new NotFoundException("Loan"));
    LoanPermissions.requireManage(loan, me);
    return new LoanRecoveries(
        loan.getLoanNumber(),
        loan.getStatus().name(),
        loan.getWrittenOffAt(),
        loan.getPrincipalWrittenOff(),
        loan.getInterestWaived(),
        queries.recovered(loan.getId()),
        queries.ofLoan(loan.getId()));
  }

  // ------------------------------------------------------------------ record

  /** Records a recovery once per idempotency key; the loan row is locked first. */
  @Transactional
  public IdempotencyService.Result record(
      String loanNumber,
      RecoveryRequest r,
      UUID idempotencyKey,
      AuthenticatedUser me,
      ClientInfo client) {
    LoanAccount loan =
        loans
            .findByLoanNumberForUpdate(loanNumber)
            .orElseThrow(() -> new NotFoundException("Loan"));
    LoanPermissions.requireManage(loan, me);
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("loanNumber", loanNumber);
    request.put("body", r);
    return idempotency.execute(
        me.userId(), idempotencyKey, ENDPOINT, request, () -> doRecord(loan, r, me, client));
  }

  private RecoveryResponse doRecord(
      LoanAccount loan, RecoveryRequest r, AuthenticatedUser me, ClientInfo client) {
    if (loan.getStatus() != LoanStatus.WRITTEN_OFF) {
      throw new BusinessRuleException(
          "LOAN_NOT_WRITTEN_OFF",
          "This loan is "
              + loan.getStatus().name()
              + ": a recovery is only for a written-off loan"
              + (loan.getStatus() == LoanStatus.ACTIVE ? "; record a collection instead" : ""));
    }
    if (r.method() == PaymentMethod.RENEWAL) {
      throw ValidationFailedException.of("method", "RENEWAL is recorded by a loan renewal only");
    }
    String reference = Texts.clean(r.referenceNo());
    if (r.method().needsReference() && reference == null) {
      throw ValidationFailedException.of("referenceNo", "is required for " + r.method().name());
    }
    LocalDate today = time.today();
    LocalDate writtenOffOn = loan.getWrittenOffAt().atZone(IST).toLocalDate();
    LocalDate date = date(r.recoveryDate(), today, writtenOffOn);
    String backdateReason = Texts.clean(r.backdateReason());
    if (date.isBefore(today) && backdateReason == null) {
      throw ValidationFailedException.of("backdateReason", "is required for a back-dated recovery");
    }
    if (!date.isBefore(today) && backdateReason != null) {
      throw ValidationFailedException.of("backdateReason", "is only for a back-dated recovery");
    }
    BigDecimal amount = r.amount().setScale(2);
    BigDecimal recovered = queries.recovered(loan.getId());
    Map<String, String> warnings = warnings(loan, recovered, amount);
    LoanOrigination.requireAcknowledged(warnings, r.acknowledgedWarnings());

    CashAccounts.Account paidInto =
        accounts.byCode(
            r.method() == PaymentMethod.CASH ? AccountCodes.CASH_BUSINESS : AccountCodes.BANK_UPI);
    String receipt =
        numbers.nextInPeriod(
            NumberSequenceService.RECEIPT, today.format(CollectionService.RECEIPT_DAY));
    Long id =
        jdbc.queryForObject(
            """
            INSERT INTO loan_recoveries (receipt_number, loan_id, customer_id, recovery_date,
                                         amount, method, cash_account_id, reference_no, notes,
                                         backdate_reason, created_by)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            RETURNING id
            """,
            Long.class,
            receipt,
            loan.getId(),
            loan.getCustomerId(),
            date,
            amount,
            r.method().name(),
            paidInto.id(),
            reference,
            Texts.cleanMultiline(r.notes()),
            backdateReason,
            me.userId());
    LedgerPostingService.Posted journal =
        ledger.post(
            Posting.builder(
                    JournalType.RECOVERY,
                    date,
                    "Recovery " + receipt + " on written-off loan " + loan.getLoanNumber())
                .loan(loan.getId())
                .recovery(id)
                .actor(me.userId())
                .debit(paidInto.code(), null, amount)
                .credit(AccountCodes.RECOVERY_INCOME, loan.getId(), amount)
                .build());

    Map<String, Object> details = new LinkedHashMap<>();
    details.put("loanNumber", loan.getLoanNumber());
    details.put("amount", amount.toPlainString());
    details.put("method", r.method().name());
    details.put("recoveryDate", date.toString());
    details.put("backdateReason", backdateReason);
    details.put("account", paidInto.code());
    details.put("recoveredBefore", recovered.toPlainString());
    details.put("journalNo", journal.journalNo());
    details.put("acknowledgedWarnings", List.copyOf(warnings.keySet()));
    audit.record(
        AuditEntry.of(AuditAction.RECOVERY_POSTED)
            .actor(me.userId(), me.role())
            .entity("RECOVERY", receipt)
            .after(details)
            .client(client)
            .build());
    return queries.get(receipt);
  }

  /** Today by default; not in the future and not before the day the loan was written off. */
  static LocalDate date(LocalDate given, LocalDate today, LocalDate writtenOffOn) {
    LocalDate date = given == null ? today : given;
    if (date.isAfter(today)) {
      throw ValidationFailedException.of("recoveryDate", "must not be in the future");
    }
    if (date.isBefore(writtenOffOn)) {
      throw ValidationFailedException.of(
          "recoveryDate",
          "must not be before the write-off (" + writtenOffOn.format(DISPLAY_DATE) + ")");
    }
    return date;
  }

  /**
   * {@code RECOVERY_EXCEEDS_WRITTEN_OFF} when the recoveries would exceed everything the loan
   * forgave (principal written off + interest waived): possible, but usually a typing mistake.
   */
  static Map<String, String> warnings(
      LoanAccount loan, BigDecimal recoveredBefore, BigDecimal amount) {
    Map<String, String> warnings = new LinkedHashMap<>();
    BigDecimal forgiven = loan.getPrincipalWrittenOff().add(loan.getInterestWaived());
    BigDecimal after = recoveredBefore.add(amount);
    if (after.compareTo(forgiven) > 0) {
      warnings.put(
          "RECOVERY_EXCEEDS_WRITTEN_OFF",
          "Recoveries would total "
              + Rupees.format(after)
              + ", more than the "
              + Rupees.format(forgiven)
              + " written off and waived on this loan. Check the amount.");
    }
    return warnings;
  }

  // ------------------------------------------------------------------ reverse

  /** Reverses a recovery with a reason, dated today, once per key. */
  @Transactional
  public IdempotencyService.Result reverse(
      String receiptNumber,
      ReasonRequest body,
      UUID idempotencyKey,
      AuthenticatedUser me,
      ClientInfo client) {
    String reason = Texts.clean(body.reason());
    Map<String, Object> request = new LinkedHashMap<>();
    request.put("receiptNumber", receiptNumber);
    request.put("reason", reason);
    return idempotency.execute(
        me.userId(),
        idempotencyKey,
        REVERSE_ENDPOINT,
        request,
        () -> doReverse(receiptNumber, reason, me, client));
  }

  private RecoveryResponse doReverse(
      String receiptNumber, String reason, AuthenticatedUser me, ClientInfo client) {
    Map<String, Object> r =
        jdbc
            .queryForList(
                "SELECT id, loan_id, amount, status, cash_account_id FROM loan_recoveries"
                    + " WHERE receipt_number = ? FOR UPDATE",
                receiptNumber)
            .stream()
            .findFirst()
            .orElseThrow(() -> new NotFoundException("Recovery"));
    long loanId = ((Number) r.get("loan_id")).longValue();
    LoanAccount loan = loans.findById(loanId).orElseThrow();
    LoanPermissions.requireManage(loan, me);
    if (!"POSTED".equals(r.get("status"))) {
      throw new ConflictException(
          "RECOVERY_ALREADY_REVERSED", "Recovery " + receiptNumber + " is already reversed");
    }
    long id = ((Number) r.get("id")).longValue();
    BigDecimal amount = (BigDecimal) r.get("amount");
    CashAccounts.Account paidInto = accounts.byId(((Number) r.get("cash_account_id")).longValue());
    Long original =
        jdbc.queryForObject(
            "SELECT id FROM ledger_journals WHERE recovery_id = ?"
                + " AND reversal_of_journal_id IS NULL",
            Long.class,
            id);
    LedgerPostingService.Posted journal =
        ledger.post(
            Posting.builder(
                    JournalType.RECOVERY,
                    time.today(),
                    "Reversal of recovery " + receiptNumber + ": " + reason)
                .loan(loanId)
                .recovery(id)
                .reversalOf(original)
                .actor(me.userId())
                .debit(AccountCodes.RECOVERY_INCOME, loanId, amount)
                .credit(paidInto.code(), null, amount)
                .build());
    jdbc.update(
        "UPDATE loan_recoveries SET status = 'REVERSED', reversal_reason = ?, reversed_by = ?,"
            + " reversed_at = ? WHERE id = ?",
        reason,
        me.userId(),
        Timestamp.from(time.now()),
        id);
    audit.record(
        AuditEntry.of(AuditAction.RECOVERY_REVERSED)
            .actor(me.userId(), me.role())
            .entity("RECOVERY", receiptNumber)
            .after(
                Map.of(
                    "loanNumber", loan.getLoanNumber(),
                    "amount", amount.toPlainString(),
                    "reason", reason,
                    "journalNo", journal.journalNo()))
            .client(client)
            .build());
    return queries.get(receiptNumber);
  }
}
