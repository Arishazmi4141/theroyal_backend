package com.theroyal.loan.settlement;

import jakarta.validation.constraints.Size;

/** POST /loans/{loanNumber}/close: an optional closing note. */
public record CloseRequest(@Size(max = 500) String note) {}
