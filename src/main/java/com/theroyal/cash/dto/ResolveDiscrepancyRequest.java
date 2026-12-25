package com.theroyal.cash.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** The admin's remarks closing a pending handover difference (Q-15). */
public record ResolveDiscrepancyRequest(@NotBlank @Size(min = 5, max = 500) String remarks) {}
