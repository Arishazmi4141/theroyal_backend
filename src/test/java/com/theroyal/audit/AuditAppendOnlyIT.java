package com.theroyal.audit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theroyal.audit.repository.AuditLogRepository;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.support.IntegrationTest;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;

/** The audit log cannot be edited or deleted, even with direct SQL. */
class AuditAppendOnlyIT extends IntegrationTest {

  @Autowired AuditService audit;
  @Autowired AuditLogRepository auditLogs;

  long insert() {
    audit.record(
        AuditEntry.of(AuditAction.USER_UPDATED)
            .entity("USER", "it-append-only")
            .after(Map.of("probe", "true"))
            .build());
    em.flush();
    return auditLogs
        .findByEntityTypeAndEntityIdOrderByIdAsc("USER", "it-append-only")
        .getFirst()
        .getId();
  }

  @Test
  void insertWorksAndStoresJson() {
    long id = insert();
    assertThat(
            jdbc.queryForObject(
                "SELECT after_data->>'probe' FROM audit_logs WHERE id = ?", String.class, id))
        .isEqualTo("true");
  }

  @Test
  void updateIsRejected() {
    long id = insert();
    assertThatThrownBy(
            () -> jdbc.update("UPDATE audit_logs SET action = 'LOGOUT' WHERE id = ?", id))
        .isInstanceOf(DataAccessException.class)
        .rootCause()
        .hasMessageContaining("append-only");
  }

  @Test
  void deleteIsRejected() {
    long id = insert();
    assertThatThrownBy(() -> jdbc.update("DELETE FROM audit_logs WHERE id = ?", id))
        .isInstanceOf(DataAccessException.class)
        .rootCause()
        .hasMessageContaining("append-only");
  }
}
