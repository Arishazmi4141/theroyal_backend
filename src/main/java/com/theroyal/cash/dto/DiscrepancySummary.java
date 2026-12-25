package com.theroyal.cash.dto;

import java.math.BigDecimal;

/**
 * Pending handover differences (A-24 card): count and total of each kind.
 *
 * @param acceptedShortage resolved shortages still on the books (in collectors' cash-in-hand)
 * @param acceptedExcess resolved excesses still on the books (cash-in-hand below zero)
 */
public record DiscrepancySummary(
    int pendingShortages,
    BigDecimal pendingShortageAmount,
    int pendingExcesses,
    BigDecimal pendingExcessAmount,
    BigDecimal acceptedShortage,
    BigDecimal acceptedExcess) {}
