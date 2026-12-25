package com.theroyal.audit.service;

import com.theroyal.audit.entity.AuditLog;
import com.theroyal.audit.repository.AuditLogRepository;
import com.theroyal.common.web.RequestIdFilter;
import java.time.Clock;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes audit records inside the caller's transaction, so an audited change and its audit row
 * commit or roll back together. Called outside a transaction, it commits on its own.
 */
@Service
public class AuditService {

  private static final int MAX_ENTITY_ID = 64;

  private final AuditLogRepository repository;
  private final Clock clock;

  public AuditService(AuditLogRepository repository, Clock clock) {
    this.repository = repository;
    this.clock = clock;
  }

  @Transactional
  public void record(AuditEntry entry) {
    String entityId = entry.entityId();
    if (entityId != null && entityId.length() > MAX_ENTITY_ID) {
      entityId = entityId.substring(0, MAX_ENTITY_ID);
    }
    repository.save(
        new AuditLog(
            entry.actorUserId(),
            entry.actorRole(),
            entry.action().name(),
            entry.entityType(),
            entityId,
            entry.before(),
            entry.after(),
            entry.client().ip(),
            entry.client().userAgent(),
            RequestIdFilter.currentTraceId(),
            clock.instant()));
  }
}
