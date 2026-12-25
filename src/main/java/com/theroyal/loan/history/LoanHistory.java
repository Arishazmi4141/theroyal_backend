package com.theroyal.loan.history;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A loan's history (A-10 History tab, docs/07 §2.5): renewal links, schedule versions, a summary of
 * its receipts and one timeline of everything that happened to it, oldest first. Built from the
 * financial records themselves (not the audit log), so it shows what is in the books.
 */
public record LoanHistory(
    String loanNumber,
    String loanType,
    String status,
    Customer customer,
    Renewal renewedFrom,
    Renewal renewedInto,
    Receipts receipts,
    List<ScheduleVersion> scheduleVersions,
    List<Event> events) {

  public record Customer(UUID id, String customerRef, String name) {}

  /** The other loan of a renewal. */
  public record Renewal(
      String loanNumber, String loanType, LocalDate renewalDate, String mode, String link) {}

  /**
   * Receipts of the loan (the Payments tab lists them).
   *
   * @param collected net of reversals, renewal settlements included
   */
  public record Receipts(
      int posted, int reversed, BigDecimal collected, LocalDate lastPaymentDate) {}

  public record ScheduleVersion(
      int versionNo,
      String reason,
      LocalDate effectiveDate,
      BigDecimal installmentAmount,
      int installmentCount,
      BigDecimal segmentTotal,
      String note,
      Instant createdAt,
      String createdBy) {}

  /**
   * One event.
   *
   * @param at when it was recorded
   * @param date the business date it applies to (disbursement, effective or posting date)
   * @param type stable code: DISBURSED, RENEWED_FROM, RENEWED_INTO, TOPUP_REQUESTED,
   *     TOPUP_DISBURSED, TOPUP_REJECTED, TOPUP_CANCELLED, RESCHEDULED, HOLIDAY_RESCHEDULED,
   *     INTEREST_WAIVED, SETTLEMENT_DISCOUNT, REVERSAL_REQUESTED, REVERSAL_REJECTED,
   *     RECEIPT_REVERSED, WRITTEN_OFF, RECOVERY, RECOVERY_REVERSED, CLOSED, CANCELLED
   * @param reference journal, receipt or loan number the event produced
   * @param link in-app page of the reference, when there is one
   */
  public record Event(
      Instant at,
      LocalDate date,
      String type,
      String title,
      String detail,
      BigDecimal amount,
      String reference,
      String link,
      String actor) {}
}
