package com.theroyal.loan.history;

import com.theroyal.common.money.Rupees;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.history.LoanHistory.Event;
import com.theroyal.loan.service.LoanLinks;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.security.ScopeDeniedException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Builds {@link LoanHistory} from the loan's own records: schedule versions, top-ups, adjustments,
 * renewals, reversal requests and reversals, recoveries and the loan's status fields. Individual
 * receipts are summarised (the Payments tab lists them); their reversals are events.
 */
@Service
public class LoanHistoryService {

  private static final ZoneId IST = ZoneId.of("Asia/Kolkata");

  private final LoanQueryService loans;
  private final NamedParameterJdbcTemplate jdbc;

  public LoanHistoryService(LoanQueryService loans, NamedParameterJdbcTemplate jdbc) {
    this.loans = loans;
    this.jdbc = jdbc;
  }

  /** Every loan of a type the caller views in full; anything else is 404 (audited). */
  @Transactional(noRollbackFor = ScopeDeniedException.class)
  public LoanHistory history(String loanNumber, AuthenticatedUser me, ClientInfo client) {
    LoanQueryService.Access access = loans.requireReadable(loanNumber, me, client);
    if (!access.full()) {
      throw new ScopeDeniedException("Loan");
    }
    LoanAccount loan = access.loan();
    MapSqlParameterSource p = new MapSqlParameterSource("id", loan.getId());

    LoanHistory.Customer customer =
        jdbc.queryForObject(
            "SELECT public_id, customer_ref, full_name FROM customers WHERE id = :cid",
            new MapSqlParameterSource("cid", loan.getCustomerId()),
            (rs, i) ->
                new LoanHistory.Customer(
                    rs.getObject("public_id", UUID.class),
                    rs.getString("customer_ref"),
                    rs.getString("full_name")));

    List<Event> events = new ArrayList<>();
    events.add(disbursed(loan, p));
    LoanHistory.Renewal from = renewal(p, true, events);
    topups(p, events);
    List<LoanHistory.ScheduleVersion> versions = versions(p, events);
    adjustments(p, events);
    reversals(p, events);
    statusEvents(loan, p, events);
    recoveries(p, events);
    LoanHistory.Renewal into = renewal(p, false, events);
    // Stable: events recorded in the same transaction keep the order above.
    events.sort(Comparator.comparing(Event::at));

    return new LoanHistory(
        loan.getLoanNumber(),
        loan.getLoanType().name(),
        loan.getStatus().name(),
        customer,
        from,
        into,
        receipts(p),
        versions,
        events);
  }

  // ------------------------------------------------------------------ parts

  /** The original contract (schedule version 1): later top-ups and reschedules have events. */
  private Event disbursed(LoanAccount loan, MapSqlParameterSource p) {
    return jdbc.queryForObject(
        """
        SELECT l.created_at, l.disbursement_date, l.disbursement_method, l.original_principal,
               v.segment_total AS total_payable, v.installment_count, v.installment_amount,
               coalesce((SELECT j.journal_no FROM ledger_journals j
                          WHERE j.loan_id = l.id AND j.txn_type = 'DISBURSEMENT'),
                        (SELECT j.journal_no FROM ledger_journals j
                           JOIN loan_renewals r ON r.id = j.renewal_id
                          WHERE r.new_loan_id = l.id)) AS journal_no,
               u.full_name AS actor
          FROM loan_accounts l
          JOIN loan_schedule_versions v ON v.loan_id = l.id AND v.version_no = 1
          LEFT JOIN users u ON u.id = l.created_by
         WHERE l.id = :id
        """,
        p,
        (rs, i) ->
            new Event(
                instant(rs, "created_at"),
                rs.getObject("disbursement_date", LocalDate.class),
                "DISBURSED",
                "Loan disbursed",
                "Principal "
                    + Rupees.format(rs.getBigDecimal("original_principal"))
                    + " by "
                    + rs.getString("disbursement_method")
                    + "; payable "
                    + Rupees.format(rs.getBigDecimal("total_payable"))
                    + " in "
                    + rs.getInt("installment_count")
                    + " installments of "
                    + Rupees.format(rs.getBigDecimal("installment_amount")),
                rs.getBigDecimal("original_principal"),
                rs.getString("journal_no"),
                null,
                rs.getString("actor")));
  }

  /** The renewal this loan came from ({@code asNew}) or went into; adds its event. */
  private LoanHistory.Renewal renewal(MapSqlParameterSource p, boolean asNew, List<Event> events) {
    String self = asNew ? "r.new_loan_id" : "r.old_loan_id";
    String other = asNew ? "r.old_loan_id" : "r.new_loan_id";
    List<LoanHistory.Renewal> found =
        jdbc.query(
            """
            SELECT r.renewal_date, r.mode, r.old_outstanding, r.waived_amount,
                   r.carried_forward_amount, r.net_cash_disbursed, r.reason, r.created_at,
                   o.loan_number, o.loan_type, u.full_name AS actor,
                   (SELECT j.journal_no FROM ledger_journals j WHERE j.renewal_id = r.id)
                       AS journal_no
              FROM loan_renewals r
              JOIN loan_accounts o ON o.id = {other}
              LEFT JOIN users u ON u.id = r.created_by
             WHERE {self} = :id
            """
                .replace("{self}", self)
                .replace("{other}", other),
            p,
            (rs, i) -> {
              String otherNo = rs.getString("loan_number");
              String link = LoanLinks.admin(LoanType.valueOf(rs.getString("loan_type")), otherNo);
              String mode = rs.getString("mode");
              String detail =
                  ("CARRY_FORWARD".equals(mode)
                          ? "Carry-forward: old dues "
                              + Rupees.format(rs.getBigDecimal("old_outstanding"))
                              + " (carried "
                              + Rupees.format(rs.getBigDecimal("carried_forward_amount"))
                              + ", waived "
                              + Rupees.format(rs.getBigDecimal("waived_amount"))
                              + "), net cash "
                              + Rupees.format(rs.getBigDecimal("net_cash_disbursed"))
                          : "Settle and new: the old loan was paid in full first")
                      + ". "
                      + rs.getString("reason");
              events.add(
                  new Event(
                      instant(rs, "created_at"),
                      rs.getObject("renewal_date", LocalDate.class),
                      asNew ? "RENEWED_FROM" : "RENEWED_INTO",
                      asNew ? "Created by renewal of " + otherNo : "Renewed into " + otherNo,
                      detail,
                      asNew
                          ? rs.getBigDecimal("carried_forward_amount")
                          : rs.getBigDecimal("old_outstanding"),
                      otherNo,
                      link,
                      rs.getString("actor")));
              return new LoanHistory.Renewal(
                  otherNo,
                  rs.getString("loan_type"),
                  rs.getObject("renewal_date", LocalDate.class),
                  mode,
                  link);
            });
    return found.isEmpty() ? null : found.get(0);
  }

  private void topups(MapSqlParameterSource p, List<Event> events) {
    jdbc.query(
        """
        SELECT t.public_id, t.requested_amount, t.reason, t.requested_at, t.status, t.amount,
               t.interest_amount, t.new_installment_amount, t.effective_date,
               t.disbursement_method, t.decided_at, t.decision_note,
               rq.full_name AS requested_by, dc.full_name AS decided_by,
               (SELECT j.journal_no FROM ledger_journals j WHERE j.topup_id = t.id) AS journal_no
          FROM loan_topups t
          JOIN users rq ON rq.id = t.requested_by
          LEFT JOIN users dc ON dc.id = t.decided_by
         WHERE t.loan_id = :id
         ORDER BY t.requested_at, t.id
        """,
        p,
        rs -> {
          String link = "/admin/topups/" + rs.getObject("public_id", UUID.class);
          Instant requestedAt = instant(rs, "requested_at");
          events.add(
              new Event(
                  requestedAt,
                  istDate(requestedAt),
                  "TOPUP_REQUESTED",
                  "Top-up requested",
                  rs.getString("reason"),
                  rs.getBigDecimal("requested_amount"),
                  null,
                  link,
                  rs.getString("requested_by")));
          String status = rs.getString("status");
          Instant decidedAt = instant(rs, "decided_at");
          if (decidedAt == null) {
            return;
          }
          switch (status) {
            case "DISBURSED" ->
                events.add(
                    new Event(
                        decidedAt,
                        rs.getObject("effective_date", LocalDate.class),
                        "TOPUP_DISBURSED",
                        "Top-up disbursed",
                        Rupees.format(rs.getBigDecimal("amount"))
                            + " by "
                            + rs.getString("disbursement_method")
                            + ", interest "
                            + Rupees.format(rs.getBigDecimal("interest_amount"))
                            + "; new installment "
                            + Rupees.format(rs.getBigDecimal("new_installment_amount"))
                            + " from "
                            + rs.getObject("effective_date", LocalDate.class),
                        rs.getBigDecimal("amount"),
                        rs.getString("journal_no"),
                        link,
                        rs.getString("decided_by")));
            case "REJECTED", "CANCELLED" ->
                events.add(
                    new Event(
                        decidedAt,
                        istDate(decidedAt),
                        "TOPUP_" + status,
                        "REJECTED".equals(status) ? "Top-up rejected" : "Top-up request cancelled",
                        rs.getString("decision_note"),
                        rs.getBigDecimal("requested_amount"),
                        null,
                        link,
                        rs.getString("decided_by")));
            default -> {
              // APPROVED is not a resting state (approval disburses, D-76).
            }
          }
        });
  }

  private List<LoanHistory.ScheduleVersion> versions(MapSqlParameterSource p, List<Event> events) {
    return jdbc.query(
        """
        SELECT v.version_no, v.reason, v.effective_date, v.installment_amount,
               v.installment_count, v.segment_total, v.note, v.created_at, u.full_name AS actor
          FROM loan_schedule_versions v LEFT JOIN users u ON u.id = v.created_by
         WHERE v.loan_id = :id
         ORDER BY v.version_no
        """,
        p,
        (rs, i) -> {
          LoanHistory.ScheduleVersion v =
              new LoanHistory.ScheduleVersion(
                  rs.getInt("version_no"),
                  rs.getString("reason"),
                  rs.getObject("effective_date", LocalDate.class),
                  rs.getBigDecimal("installment_amount"),
                  rs.getInt("installment_count"),
                  rs.getBigDecimal("segment_total"),
                  rs.getString("note"),
                  instant(rs, "created_at"),
                  rs.getString("actor"));
          if ("RESCHEDULE".equals(v.reason()) || "HOLIDAY_RESCHEDULE".equals(v.reason())) {
            boolean holiday = "HOLIDAY_RESCHEDULE".equals(v.reason());
            events.add(
                new Event(
                    v.createdAt(),
                    v.effectiveDate(),
                    holiday ? "HOLIDAY_RESCHEDULED" : "RESCHEDULED",
                    holiday ? "Moved for a holiday" : "Rescheduled",
                    "Version "
                        + v.versionNo()
                        + ": "
                        + v.installmentCount()
                        + " installment(s) totalling "
                        + Rupees.format(v.segmentTotal())
                        + (v.note() == null ? "" : ". " + v.note()),
                    v.segmentTotal(),
                    "v" + v.versionNo(),
                    null,
                    v.createdBy()));
          }
          return v;
        });
  }

  /** Waivers and discounts; write-offs are shown with the loan's WRITTEN_OFF event. */
  private void adjustments(MapSqlParameterSource p, List<Event> events) {
    jdbc.query(
        """
        SELECT a.type, a.amount, a.reason, a.renewal_id, a.created_at, u.full_name AS actor
          FROM loan_adjustments a JOIN users u ON u.id = a.approved_by
         WHERE a.loan_id = :id AND a.type <> 'WRITE_OFF'
         ORDER BY a.created_at, a.id
        """,
        p,
        rs -> {
          String type = rs.getString("type");
          boolean renewal = rs.getObject("renewal_id") != null;
          String title =
              switch (type) {
                case "INTEREST_WAIVER" ->
                    renewal ? "Interest waived on renewal" : "Interest waived";
                case "SETTLEMENT_DISCOUNT" -> "Settlement discount";
                default -> "Adjustment (" + type + ")";
              };
          Instant at = instant(rs, "created_at");
          events.add(
              new Event(
                  at,
                  istDate(at),
                  "SETTLEMENT_DISCOUNT".equals(type)
                      ? "SETTLEMENT_DISCOUNT"
                      : "INTEREST_WAIVER".equals(type) ? "INTEREST_WAIVED" : type,
                  title,
                  rs.getString("reason"),
                  rs.getBigDecimal("amount"),
                  null,
                  null,
                  rs.getString("actor")));
        });
  }

  private void reversals(MapSqlParameterSource p, List<Event> events) {
    jdbc.query(
        """
        SELECT q.status, q.reason, q.requested_at, q.decided_at, q.decision_note,
               pm.receipt_number, pm.amount, rq.full_name AS requested_by,
               dc.full_name AS decided_by
          FROM reversal_requests q
          JOIN payments pm ON pm.id = q.payment_id
          JOIN users rq ON rq.id = q.requested_by
          LEFT JOIN users dc ON dc.id = q.decided_by
         WHERE pm.loan_id = :id
         ORDER BY q.requested_at, q.id
        """,
        p,
        rs -> {
          String receipt = rs.getString("receipt_number");
          Instant at = instant(rs, "requested_at");
          events.add(
              new Event(
                  at,
                  istDate(at),
                  "REVERSAL_REQUESTED",
                  "Reversal of " + receipt + " requested",
                  rs.getString("reason"),
                  rs.getBigDecimal("amount"),
                  receipt,
                  "/admin/collections/" + receipt,
                  rs.getString("requested_by")));
          Instant decided = instant(rs, "decided_at");
          if ("REJECTED".equals(rs.getString("status")) && decided != null) {
            events.add(
                new Event(
                    decided,
                    istDate(decided),
                    "REVERSAL_REJECTED",
                    "Reversal of " + receipt + " rejected",
                    rs.getString("decision_note"),
                    rs.getBigDecimal("amount"),
                    receipt,
                    "/admin/collections/" + receipt,
                    rs.getString("decided_by")));
          }
        });
    jdbc.query(
        """
        SELECT r.reason, r.reversed_at, pm.receipt_number, pm.amount, pm.payment_date,
               j.journal_no, j.txn_date, u.full_name AS actor
          FROM payment_reversals r
          JOIN payments pm ON pm.id = r.payment_id
          JOIN ledger_journals j ON j.id = r.journal_id
          JOIN users u ON u.id = r.reversed_by
         WHERE pm.loan_id = :id
         ORDER BY r.reversed_at, r.id
        """,
        p,
        rs -> {
          String receipt = rs.getString("receipt_number");
          events.add(
              new Event(
                  instant(rs, "reversed_at"),
                  rs.getObject("txn_date", LocalDate.class),
                  "RECEIPT_REVERSED",
                  "Receipt " + receipt + " reversed",
                  "Paid on "
                      + rs.getObject("payment_date", LocalDate.class)
                      + " ("
                      + rs.getString("journal_no")
                      + "). "
                      + rs.getString("reason"),
                  rs.getBigDecimal("amount"),
                  receipt,
                  "/admin/collections/" + receipt,
                  rs.getString("actor")));
        });
  }

  /** Write-off, closure and cancellation, from the loan's status fields. */
  private void statusEvents(LoanAccount loan, MapSqlParameterSource p, List<Event> events) {
    jdbc.query(
        """
        SELECT l.written_off_at, l.principal_written_off, wu.full_name AS written_off_by,
               (SELECT string_agg(a.reason, '; ') FROM loan_adjustments a
                 WHERE a.loan_id = l.id AND a.type = 'WRITE_OFF') AS write_off_reason,
               (SELECT j.journal_no FROM ledger_journals j
                 WHERE j.loan_id = l.id AND j.txn_type = 'WRITE_OFF') AS write_off_journal,
               l.closed_at, l.closure_note, cu.full_name AS closed_by,
               l.cancelled_at, l.cancel_reason, xu.full_name AS cancelled_by,
               (SELECT j.journal_no FROM ledger_journals j
                 WHERE j.loan_id = l.id AND j.txn_type = 'DISBURSEMENT_REVERSAL') AS cancel_journal
          FROM loan_accounts l
          LEFT JOIN users wu ON wu.id = l.written_off_by
          LEFT JOIN users cu ON cu.id = l.closed_by
          LEFT JOIN users xu ON xu.id = l.cancelled_by
         WHERE l.id = :id
        """,
        p,
        rs -> {
          Instant writtenOff = instant(rs, "written_off_at");
          if (writtenOff != null) {
            events.add(
                new Event(
                    writtenOff,
                    istDate(writtenOff),
                    "WRITTEN_OFF",
                    "Loan written off",
                    "Principal written off "
                        + Rupees.format(rs.getBigDecimal("principal_written_off"))
                        + ". "
                        + rs.getString("write_off_reason"),
                    rs.getBigDecimal("principal_written_off"),
                    rs.getString("write_off_journal"),
                    null,
                    rs.getString("written_off_by")));
          }
          Instant closed = instant(rs, "closed_at");
          if (closed != null && loan.getStatus().name().equals("CLOSED")) {
            events.add(
                new Event(
                    closed,
                    istDate(closed),
                    "CLOSED",
                    "Loan closed",
                    rs.getString("closure_note"),
                    null,
                    null,
                    null,
                    rs.getString("closed_by")));
          }
          Instant cancelled = instant(rs, "cancelled_at");
          if (cancelled != null) {
            events.add(
                new Event(
                    cancelled,
                    istDate(cancelled),
                    "CANCELLED",
                    "Loan cancelled",
                    "Disbursement reversed. " + rs.getString("cancel_reason"),
                    loan.getOriginalPrincipal(),
                    rs.getString("cancel_journal"),
                    null,
                    rs.getString("cancelled_by")));
          }
        });
  }

  private void recoveries(MapSqlParameterSource p, List<Event> events) {
    jdbc.query(
        """
        SELECT r.receipt_number, r.recovery_date, r.amount, r.method, r.notes, r.created_at,
               r.status, r.reversal_reason, r.reversed_at, cu.full_name AS created_by,
               ru.full_name AS reversed_by
          FROM loan_recoveries r
          JOIN users cu ON cu.id = r.created_by
          LEFT JOIN users ru ON ru.id = r.reversed_by
         WHERE r.loan_id = :id
         ORDER BY r.created_at, r.id
        """,
        p,
        rs -> {
          String receipt = rs.getString("receipt_number");
          events.add(
              new Event(
                  instant(rs, "created_at"),
                  rs.getObject("recovery_date", LocalDate.class),
                  "RECOVERY",
                  "Recovery " + receipt + " received",
                  "By " + rs.getString("method") + note(rs.getString("notes")),
                  rs.getBigDecimal("amount"),
                  receipt,
                  null,
                  rs.getString("created_by")));
          Instant reversed = instant(rs, "reversed_at");
          if (reversed != null) {
            events.add(
                new Event(
                    reversed,
                    istDate(reversed),
                    "RECOVERY_REVERSED",
                    "Recovery " + receipt + " reversed",
                    rs.getString("reversal_reason"),
                    rs.getBigDecimal("amount"),
                    receipt,
                    null,
                    rs.getString("reversed_by")));
          }
        });
  }

  private LoanHistory.Receipts receipts(MapSqlParameterSource p) {
    return jdbc.queryForObject(
        """
        SELECT count(*) FILTER (WHERE status = 'POSTED') AS posted,
               count(*) FILTER (WHERE status = 'REVERSED') AS reversed,
               coalesce(sum(amount) FILTER (WHERE status = 'POSTED'), 0) AS collected,
               max(payment_date) FILTER (WHERE status = 'POSTED') AS last_payment
          FROM payments WHERE loan_id = :id
        """,
        p,
        (rs, i) ->
            new LoanHistory.Receipts(
                rs.getInt("posted"),
                rs.getInt("reversed"),
                rs.getBigDecimal("collected").setScale(2),
                rs.getObject("last_payment", LocalDate.class)));
  }

  // ------------------------------------------------------------------ helpers

  private static Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp t = rs.getTimestamp(column);
    return t == null ? null : t.toInstant();
  }

  private static LocalDate istDate(Instant at) {
    return at.atZone(IST).toLocalDate();
  }

  private static String note(String notes) {
    return notes == null || notes.isBlank() ? "" : ". " + notes;
  }
}
