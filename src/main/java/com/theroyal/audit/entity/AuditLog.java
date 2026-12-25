package com.theroyal.audit.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.Map;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

/** One audit record. Append-only: the entity is immutable and the table rejects UPDATE/DELETE. */
@Entity
@Immutable
@Table(name = "audit_logs")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AuditLog {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "actor_user_id", updatable = false)
  private Long actorUserId;

  @Column(name = "actor_role", length = 30, updatable = false)
  private String actorRole;

  @Column(nullable = false, length = 60, updatable = false)
  private String action;

  @Column(name = "entity_type", length = 40, updatable = false)
  private String entityType;

  @Column(name = "entity_id", length = 64, updatable = false)
  private String entityId;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "before_data", updatable = false)
  private Map<String, Object> beforeData;

  @JdbcTypeCode(SqlTypes.JSON)
  @Column(name = "after_data", updatable = false)
  private Map<String, Object> afterData;

  @Column(length = 45, updatable = false)
  private String ip;

  @Column(name = "user_agent", length = 300, updatable = false)
  private String userAgent;

  @Column(name = "request_id", length = 64, updatable = false)
  private String requestId;

  @Column(nullable = false, updatable = false)
  private Instant at;

  public AuditLog(
      Long actorUserId,
      String actorRole,
      String action,
      String entityType,
      String entityId,
      Map<String, Object> beforeData,
      Map<String, Object> afterData,
      String ip,
      String userAgent,
      String requestId,
      Instant at) {
    this.actorUserId = actorUserId;
    this.actorRole = actorRole;
    this.action = action;
    this.entityType = entityType;
    this.entityId = entityId;
    this.beforeData = beforeData;
    this.afterData = afterData;
    this.ip = ip;
    this.userAgent = userAgent;
    this.requestId = requestId;
    this.at = at;
  }
}
