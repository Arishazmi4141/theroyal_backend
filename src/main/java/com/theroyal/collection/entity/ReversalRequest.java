package com.theroyal.collection.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** A collector's request to reverse their own wrong entry; only an admin decides (Q-27). */
@Entity
@Table(name = "reversal_requests")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class ReversalRequest {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "public_id", nullable = false, updatable = false)
  private UUID publicId;

  @Column(name = "payment_id", nullable = false, updatable = false)
  private Long paymentId;

  @Column(name = "requested_by", nullable = false, updatable = false)
  private Long requestedBy;

  @Column(nullable = false, updatable = false, length = 300)
  private String reason;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 20)
  private RequestStatus status;

  @Column(name = "requested_at", nullable = false, updatable = false)
  private Instant requestedAt;

  @Column(name = "decided_by")
  private Long decidedBy;

  @Column(name = "decided_at")
  private Instant decidedAt;

  @Column(name = "decision_note", length = 300)
  private String decisionNote;

  @Version
  @Column(nullable = false)
  private long version;

  public ReversalRequest(Long paymentId, Long requestedBy, String reason, Instant now) {
    this.publicId = UUID.randomUUID();
    this.paymentId = paymentId;
    this.requestedBy = requestedBy;
    this.reason = reason;
    this.status = RequestStatus.PENDING;
    this.requestedAt = now;
  }

  public boolean isPending() {
    return status == RequestStatus.PENDING;
  }

  public void decide(boolean approved, Long adminId, String note, Instant now) {
    if (!isPending()) {
      throw new IllegalStateException("request already decided");
    }
    this.status = approved ? RequestStatus.APPROVED : RequestStatus.REJECTED;
    this.decidedBy = adminId;
    this.decidedAt = now;
    this.decisionNote = note;
  }
}
