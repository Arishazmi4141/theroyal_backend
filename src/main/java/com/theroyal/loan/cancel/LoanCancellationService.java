package com.theroyal.loan.cancel;

import com.theroyal.accounting.entity.JournalType;
import com.theroyal.accounting.service.LedgerPostingService;
import com.theroyal.accounting.service.Posting;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.idempotency.IdempotencyService;
import com.theroyal.common.money.Rupees;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.entity.LoanStatus;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.service.LoanPermissions;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.topup.service.TopupService;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Cancelling a loan entered by mistake (owner decision OD-7): allowed at any time, but only while
 * nothing at all has happened on the loan (no receipt, even a reversed one; no top-up, renewal,
 * reschedule, waiver or write-off). The disbursement journal is undone by a DISBURSEMENT_REVERSAL
 * dated today that swaps its lines; nothing is deleted. The loan becomes CANCELLED, owes nothing
 * and keeps its number and schedule as history. The database repeats every check at commit (V14).
 */
@Service
public class LoanCancellationService {

  public static final String CANCEL_ENDPOINT = "POST /api/v1/loans/{loanNumber}/cancel";

  private record Disbursement(long journalId, String journalNo, LocalDate date) {}

  private record Plan(
      LoanAccount loan,
      List<CancelPreview.Blocker> blockers,
      Disbursement disbursement,
      List<CancelPreview.Line> reversal,
      int openTopups) {}

  private final LoanAccountRepository loans;
  private final LoanQueryService loanQueries;
  private final LedgerPostingService ledger;
  private final TopupService topups;
  private final IdempotencyService idempotency;
  private final AuditService audit;
  private final JdbcTemplate jdbc;
  private final BusinessTime time;

  public LoanCancellationService(
      LoanAccountRepository loans,
      LoanQueryService loanQueries,
      LedgerPostingService ledger,
      TopupService topups,
      IdempotencyService idempotency,
      AuditService audit,
      JdbcTemplate jdbc,
      BusinessTime time) {
    this.loans = loans;
    this.loanQueries = loanQueries;
    this.ledger = ledger;
    this.topups = topups;
    this.idempotency = idempotency;
    this.audit = audit;
    this.jdbc = jdbc;
    this.time = time;
  }

  @Transactional(readOnly = true)
  public CancelPreview preview(String loanNumber, AuthenticatedUser me) {
    LoanAccount loan =
        loans.findByLoanNumber(loanNumber).orElseThrow(() -> new NotFoundException("Loan"));
    LoanPermissions.requireManage(loan, me);
    return toPreview(plan(loan));
  }

  /** Cancels exactly once per idempotency key. */
  @Transactional
  public IdempotencyService.Result cancel(
      String loanNumber,
      CancelRequest r,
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
        me.userId(), idempotencyKey, CANCEL_ENDPOINT, request, () -> doCancel(loan, r, me, client));
  }

  private CancelResult doCancel(
      LoanAccount loan, CancelRequest r, AuthenticatedUser me, ClientInfo client) {
    String reason = Texts.clean(r == null ? null : r.reason());
    if (reason == null || reason.length() < 5) {
      throw ValidationFailedException.of("reason", "must be at least 5 characters");
    }
    if (loan.getStatus() != LoanStatus.ACTIVE) {
      throw new BusinessRuleException(
          "LOAN_NOT_ACTIVE",
          "This loan is " + loan.getStatus().name() + " and cannot be cancelled");
    }
    Plan plan = plan(loan);
    if (!plan.blockers().isEmpty()) {
      throw new BusinessRuleException(
          "LOAN_HAS_ACTIVITY",
          "This loan cannot be cancelled: "
              + plan.blockers().stream()
                  .map(CancelPreview.Blocker::message)
                  .collect(Collectors.joining("; ")));
    }

    LocalDate today = time.today();
    Disbursement d = plan.disbursement();
    Posting.Builder posting =
        Posting.builder(
                JournalType.DISBURSEMENT_REVERSAL,
                today,
                "Cancellation of " + loan.getLoanNumber() + " (reverses " + d.journalNo() + ")")
            .loan(loan.getId())
            .reversalOf(d.journalId())
            .actor(me.userId());
    for (Map<String, Object> line : lines(d.journalId())) {
      String code = (String) line.get("code");
      Long lineLoan =
          line.get("loan_id") == null ? null : ((Number) line.get("loan_id")).longValue();
      // Swap sides: what the disbursement debited is credited back, and the other way round.
      posting.credit(code, lineLoan, (BigDecimal) line.get("debit"));
      posting.debit(code, lineLoan, (BigDecimal) line.get("credit"));
    }
    String journalNo = ledger.post(posting.build()).journalNo();

    topups.cancelOpen(loan, "Loan " + loan.getLoanNumber() + " cancelled", me);
    loan.cancel(reason, time.now(), me.userId());
    loans.flush();

    Map<String, Object> details = new LinkedHashMap<>();
    details.put("loanNumber", loan.getLoanNumber());
    details.put("principal", loan.getOriginalPrincipal().toPlainString());
    details.put("disbursementDate", loan.getDisbursementDate().toString());
    details.put("reversedJournalNo", d.journalNo());
    details.put("journalNo", journalNo);
    details.put("openTopupRequestsCancelled", plan.openTopups());
    details.put("reason", reason);
    audit.record(
        AuditEntry.of(AuditAction.LOAN_CANCELLED)
            .actor(me.userId(), me.role())
            .entity("LOAN", loan.getLoanNumber())
            .after(details)
            .client(client)
            .build());
    return new CancelResult(
        journalNo, d.journalNo(), loan.getOriginalPrincipal(), loanQueries.adminView(loan));
  }

  // ------------------------------------------------------------------ plan

  private Plan plan(LoanAccount loan) {
    long id = loan.getId();
    List<CancelPreview.Blocker> blockers = new ArrayList<>();
    if (loan.getStatus() != LoanStatus.ACTIVE) {
      blockers.add(
          new CancelPreview.Blocker("LOAN_NOT_ACTIVE", "the loan is " + loan.getStatus().name()));
    }
    Map<String, Object> n =
        jdbc.queryForMap(
            """
            SELECT (SELECT count(*) FROM payments WHERE loan_id = ?) AS receipts,
                   (SELECT count(*) FROM loan_topups
                     WHERE loan_id = ? AND status = 'DISBURSED') AS topups,
                   (SELECT count(*) FROM loan_topups
                     WHERE loan_id = ? AND status IN ('REQUESTED', 'APPROVED')) AS open_topups,
                   (SELECT count(*) FROM loan_renewals
                     WHERE old_loan_id = ? OR new_loan_id = ?) AS renewals,
                   (SELECT count(*) FROM loan_schedule_versions WHERE loan_id = ?) AS versions,
                   (SELECT count(*) FROM loan_adjustments WHERE loan_id = ?) AS adjustments
            """,
            id,
            id,
            id,
            id,
            id,
            id,
            id);
    long receipts = count(n, "receipts");
    if (receipts > 0) {
      blockers.add(
          new CancelPreview.Blocker(
              "HAS_RECEIPTS",
              receipts + (receipts == 1 ? " receipt was" : " receipts were") + " recorded"));
    }
    if (count(n, "topups") > 0) {
      blockers.add(new CancelPreview.Blocker("HAS_TOPUPS", "it was topped up"));
    }
    if (count(n, "renewals") > 0) {
      blockers.add(new CancelPreview.Blocker("RENEWAL", "it is part of a renewal"));
    }
    if (count(n, "versions") > 1) {
      blockers.add(new CancelPreview.Blocker("SCHEDULE_CHANGED", "its schedule was changed"));
    }
    if (count(n, "adjustments") > 0) {
      blockers.add(
          new CancelPreview.Blocker("HAS_ADJUSTMENTS", "interest was waived or written off"));
    }

    List<Disbursement> found =
        jdbc.query(
            "SELECT id, journal_no, txn_date FROM ledger_journals"
                + " WHERE loan_id = ? AND txn_type = 'DISBURSEMENT'",
            (rs, i) ->
                new Disbursement(
                    rs.getLong("id"),
                    rs.getString("journal_no"),
                    rs.getObject("txn_date", LocalDate.class)),
            id);
    Disbursement d = found.size() == 1 ? found.get(0) : null;
    List<CancelPreview.Line> reversal = List.of();
    if (d == null) {
      // Defensive: a renewal's new loan has no disbursement journal (and is blocked above).
      if (blockers.isEmpty()) {
        blockers.add(
            new CancelPreview.Blocker(
                "NO_DISBURSEMENT_JOURNAL", "it has no disbursement journal to reverse"));
      }
    } else {
      reversal =
          lines(d.journalId()).stream()
              .map(l ->
                  new CancelPreview.Line(
                      (String) l.get("code"),
                      (String) l.get("name"),
                      (BigDecimal) l.get("credit"),
                      (BigDecimal) l.get("debit")))
              .toList();
    }
    return new Plan(loan, blockers, d, reversal, (int) count(n, "open_topups"));
  }

  private List<Map<String, Object>> lines(long journalId) {
    return jdbc.queryForList(
        "SELECT a.code, a.name, e.loan_id, e.debit, e.credit FROM ledger_entries e"
            + " JOIN ledger_accounts a ON a.id = e.account_id WHERE e.journal_id = ? ORDER BY e.id",
        journalId);
  }

  private CancelPreview toPreview(Plan p) {
    LoanAccount loan = p.loan();
    boolean ok = p.blockers().isEmpty();
    String summary;
    if (ok) {
      summary =
          "Reverses the disbursement of "
              + Rupees.format(loan.getOriginalPrincipal())
              + " (journal "
              + p.disbursement().journalNo()
              + ") with an entry dated today. The loan becomes CANCELLED, owes nothing and keeps"
              + " its number and schedule as history.";
      if (p.openTopups() > 0) {
        summary += " Its open top-up request is cancelled too.";
      }
    } else {
      summary =
          "This loan cannot be cancelled: "
              + p.blockers().stream()
                  .map(CancelPreview.Blocker::message)
                  .collect(Collectors.joining("; "))
              + ".";
    }
    return new CancelPreview(
        loan.getLoanNumber(),
        loan.getLoanType().name(),
        loan.getStatus().name(),
        ok,
        p.blockers(),
        loan.getOriginalPrincipal(),
        loan.getDisbursementDate(),
        p.disbursement() == null ? null : p.disbursement().journalNo(),
        time.today(),
        p.reversal(),
        p.openTopups(),
        summary);
  }

  private static long count(Map<String, Object> row, String key) {
    return ((Number) row.get(key)).longValue();
  }
}
