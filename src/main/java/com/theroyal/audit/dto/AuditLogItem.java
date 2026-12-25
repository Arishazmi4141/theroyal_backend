package com.theroyal.audit.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * One audit row in a list (A-27).
 *
 * @param group the action's filter group ({@code AuditCatalogue.Group})
 * @param link in-app page of the entity, when there is one
 * @param summary short text from the recorded data (changed fields, or the first values); mobile
 *     numbers are masked
 */
public record AuditLogItem(
    UUID id,
    Instant at,
    String action,
    String actionLabel,
    String group,
    AuditActor actor,
    String entityType,
    String entityId,
    String link,
    String summary,
    String ip) {}
