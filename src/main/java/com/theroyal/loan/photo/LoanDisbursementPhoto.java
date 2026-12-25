package com.theroyal.loan.photo;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.Objects;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/**
 * Proof that a loan's money was handed over: a camera photo or a payment screenshot (owner request
 * 2026-12-22). One per loan; replaced when wrong, never removed (V18 trigger).
 */
@Entity
@Table(name = "loan_disbursement_photos")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LoanDisbursementPhoto {

  @Id
  @Column(name = "loan_id", nullable = false, updatable = false)
  private Long loanId;

  @Column(name = "photo_key", nullable = false, length = 200)
  private String photoKey;

  @Column(name = "uploaded_by", nullable = false)
  private Long uploadedBy;

  @Column(name = "uploaded_at", nullable = false)
  private Instant uploadedAt;

  @Version
  @Column(nullable = false)
  private long version;

  public static LoanDisbursementPhoto create(
      Long loanId, String photoKey, Long actorId, Instant at) {
    LoanDisbursementPhoto photo = new LoanDisbursementPhoto();
    photo.loanId = Objects.requireNonNull(loanId);
    photo.replace(photoKey, actorId, at);
    return photo;
  }

  public void replace(String photoKey, Long actorId, Instant at) {
    this.photoKey = Objects.requireNonNull(photoKey);
    this.uploadedBy = Objects.requireNonNull(actorId);
    this.uploadedAt = Objects.requireNonNull(at);
  }
}
