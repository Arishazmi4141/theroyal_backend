package com.theroyal.audit.service;

import com.theroyal.audit.AuditAction;
import com.theroyal.security.ClientInfo;
import java.util.Map;

/**
 * What to audit. {@code before}/{@code after} are small maps of plain values (strings, numbers as
 * strings, booleans); never passwords, tokens or full ID numbers.
 *
 * @param actorUserId internal id of the acting user, or null for the system / anonymous
 */
public record AuditEntry(
    AuditAction action,
    Long actorUserId,
    String actorRole,
    String entityType,
    String entityId,
    Map<String, Object> before,
    Map<String, Object> after,
    ClientInfo client) {

  public static Builder of(AuditAction action) {
    return new Builder(action);
  }

  /** Fluent builder; only {@code action} is required. */
  public static final class Builder {
    private final AuditAction action;
    private Long actorUserId;
    private String actorRole;
    private String entityType;
    private String entityId;
    private Map<String, Object> before;
    private Map<String, Object> after;
    private ClientInfo client = ClientInfo.SYSTEM;

    private Builder(AuditAction action) {
      this.action = action;
    }

    public Builder actor(Long userId, String role) {
      this.actorUserId = userId;
      this.actorRole = role;
      return this;
    }

    public Builder entity(String type, String id) {
      this.entityType = type;
      this.entityId = id;
      return this;
    }

    public Builder before(Map<String, Object> data) {
      this.before = data;
      return this;
    }

    public Builder after(Map<String, Object> data) {
      this.after = data;
      return this;
    }

    public Builder client(ClientInfo client) {
      this.client = client == null ? ClientInfo.SYSTEM : client;
      return this;
    }

    public AuditEntry build() {
      return new AuditEntry(
          action, actorUserId, actorRole, entityType, entityId, before, after, client);
    }
  }
}
