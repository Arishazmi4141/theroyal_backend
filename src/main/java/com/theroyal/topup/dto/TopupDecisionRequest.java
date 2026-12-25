package com.theroyal.topup.dto;

import jakarta.validation.constraints.Size;

/** Rejecting a top-up: the note (shown to the requester) is required. */
public record TopupDecisionRequest(@Size(max = 300) String note) {}
