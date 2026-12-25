package com.theroyal.loan.settlement;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** POST /loans/{loanNumber}/write-off: why the balance is uncollectable (Q-18: admin decides). */
public record WriteOffRequest(@NotBlank @Size(min = 5, max = 300) String reason) {}
