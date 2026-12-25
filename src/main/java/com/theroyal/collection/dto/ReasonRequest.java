package com.theroyal.collection.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** A reversal or a reversal request: the reason is required (docs/09 §7: at least 5 characters). */
public record ReasonRequest(@NotBlank @Size(min = 5, max = 300) String reason) {}
