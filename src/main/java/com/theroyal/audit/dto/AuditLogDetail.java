package com.theroyal.audit.dto;

import java.util.List;
import java.util.Map;

/**
 * One audit row with everything recorded (A-27 row drawer).
 *
 * @param changes every field of {@code before} and {@code after}, the changed ones flagged
 */
public record AuditLogDetail(
    AuditLogItem entry,
    String userAgent,
    String requestId,
    Map<String, Object> before,
    Map<String, Object> after,
    List<FieldChange> changes) {

  /** A field as it was and as it became; {@code changed} is false for equal values. */
  public record FieldChange(String field, Object before, Object after, boolean changed) {}
}
