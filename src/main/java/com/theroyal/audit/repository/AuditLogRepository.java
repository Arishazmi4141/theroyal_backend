package com.theroyal.audit.repository;

import com.theroyal.audit.entity.AuditLog;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;

public interface AuditLogRepository extends JpaRepository<AuditLog, Long> {

  List<AuditLog> findByEntityTypeAndEntityIdOrderByIdAsc(String entityType, String entityId);

  List<AuditLog> findByActorUserIdOrderByIdAsc(Long actorUserId);
}
