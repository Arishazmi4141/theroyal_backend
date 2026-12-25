package com.theroyal.audit.dto;

import java.util.UUID;

/**
 * Who did it: a user (public id, username, name) and the role they acted in. Null on the entry when
 * the system acted (nightly job) or the sign-in name was unknown.
 */
public record AuditActor(UUID userId, String username, String name, String role) {}
