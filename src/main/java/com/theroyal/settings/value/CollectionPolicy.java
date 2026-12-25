package com.theroyal.settings.value;

import jakarta.validation.constraints.NotNull;

/**
 * {@code collection.policy} (A-29 tab 3).
 *
 * @param employeeBackdateAllowed [PROVISIONAL Q-30] off: only admins back-date, with a reason
 * @param employeeCashTracking [PROVISIONAL Q-14] on: per-employee cash-in-hand ledger
 */
public record CollectionPolicy(
    @NotNull Boolean employeeBackdateAllowed, @NotNull Boolean employeeCashTracking) {}
