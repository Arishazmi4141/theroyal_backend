package com.theroyal.auth.dto;

import java.time.Instant;

/** Whether a reset link can still be used (no user details: the link may have leaked). */
public record ResetTokenStatus(boolean valid, Instant expiresAt) {}
