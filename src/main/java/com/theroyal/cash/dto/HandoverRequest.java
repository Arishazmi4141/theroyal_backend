package com.theroyal.cash.dto;

import com.theroyal.accounting.dto.CashOrBank;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * A collector hands cash to the owner (spec §16, A-24, Q-15). The amount actually handed over is
 * posted; a difference from what should be handed over becomes a pending discrepancy.
 *
 * @param to where the money goes: business cash (default) or straight into the bank
 * @param differenceReason optional note on a difference (ignored when there is none)
 * @param acknowledgedWarnings {@code HANDOVER_SHORTAGE} or {@code HANDOVER_EXCESS} when the amount
 *     differs from what should be handed over (see the preview)
 */
public record HandoverRequest(
    @NotNull UUID employeeId,
    @NotNull @DecimalMin("0.01") @Digits(integer = 12, fraction = 2) BigDecimal amount,
    LocalDate date,
    CashOrBank to,
    @Size(max = 300) String differenceReason,
    @Size(max = 300) String notes,
    List<@Size(max = 40) String> acknowledgedWarnings) {}
