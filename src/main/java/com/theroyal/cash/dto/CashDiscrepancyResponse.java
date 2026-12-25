package com.theroyal.cash.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/**
 * A difference found at a cash handover (Q-15): SHORTAGE (less handed over than should have been)
 * or EXCESS (more). It never posts anything; the admin resolves it with remarks.
 *
 * @param status PENDING, RESOLVED (remarks), SUPERSEDED (a later handover's figure includes it) or
 *     CANCELLED (its handover was reversed)
 * @param handover the handover that found it: what was in hand, already accepted and handed over
 * @param supersededBy the later handover's number when SUPERSEDED
 */
public record CashDiscrepancyResponse(
    UUID id,
    String kind,
    BigDecimal amount,
    String status,
    Employee employee,
    Handover handover,
    String note,
    String remarks,
    String supersededBy,
    String closedBy,
    Instant closedAt,
    String recordedBy,
    Instant recordedAt) {

  public record Employee(UUID id, String employeeCode, String fullName) {}

  public record Handover(
      String movementNo,
      LocalDate date,
      String status,
      BigDecimal inHand,
      BigDecimal acceptedDifference,
      BigDecimal amount) {}
}
