package com.theroyal.loan.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.Immutable;

/** One version of a loan's schedule; version 1 is the original contract. */
@Entity
@Immutable
@Table(name = "loan_schedule_versions")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ScheduleVersion {

  /** Why a version was created. */
  public enum Reason {
    ORIGINAL,
    TOPUP,
    RESCHEDULE,
    HOLIDAY_RESCHEDULE
  }

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "loan_id", nullable = false)
  private Long loanId;

  @Column(name = "version_no", nullable = false)
  private int versionNo;

  @jakarta.persistence.Enumerated(jakarta.persistence.EnumType.STRING)
  @Column(nullable = false, length = 30)
  private Reason reason;

  @Column(name = "effective_date", nullable = false)
  private LocalDate effectiveDate;

  @Column(name = "installment_amount", nullable = false, precision = 14, scale = 2)
  private BigDecimal installmentAmount;

  @Column(name = "installment_count", nullable = false)
  private int installmentCount;

  @Column(name = "segment_total", nullable = false, precision = 14, scale = 2)
  private BigDecimal segmentTotal;

  @Column(length = 500)
  private String note;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "created_by")
  private Long createdBy;

  /** The top-up that created this version (reason TOPUP only). */
  @Column(name = "topup_id")
  private Long topupId;

  public ScheduleVersion(
      Long loanId,
      int versionNo,
      Reason reason,
      LocalDate effectiveDate,
      BigDecimal installmentAmount,
      int installmentCount,
      BigDecimal segmentTotal,
      String note,
      Long createdBy) {
    this.loanId = loanId;
    this.versionNo = versionNo;
    this.reason = reason;
    this.effectiveDate = effectiveDate;
    this.installmentAmount = installmentAmount;
    this.installmentCount = installmentCount;
    this.segmentTotal = segmentTotal;
    this.note = note;
    this.createdBy = createdBy;
  }

  /** A TOPUP version for the given top-up. */
  public static ScheduleVersion topup(
      Long loanId,
      int versionNo,
      long topupId,
      LocalDate effectiveDate,
      BigDecimal installmentAmount,
      int installmentCount,
      BigDecimal segmentTotal,
      String note,
      Long createdBy) {
    ScheduleVersion v =
        new ScheduleVersion(
            loanId,
            versionNo,
            Reason.TOPUP,
            effectiveDate,
            installmentAmount,
            installmentCount,
            segmentTotal,
            note,
            createdBy);
    v.topupId = topupId;
    return v;
  }
}
