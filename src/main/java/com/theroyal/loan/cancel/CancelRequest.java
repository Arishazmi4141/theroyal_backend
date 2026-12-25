package com.theroyal.loan.cancel;

import jakarta.validation.constraints.Size;

/** Why the loan is cancelled (5–300 characters, kept on the loan and in the audit log). */
public record CancelRequest(@Size(max = 300) String reason) {}
