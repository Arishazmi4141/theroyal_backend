package com.theroyal.cash.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * A collector's own cash-in-hand (E-01 tile, E-13 profile) [PROVISIONAL Q-14].
 *
 * @param tracked false when no cash collection was ever recorded for this user
 * @param pendingDiscrepancy the open difference from the caller's last handover, if any (Q-15)
 */
public record MyCashResponse(
    boolean tracked,
    BigDecimal inHand,
    BigDecimal collectedToday,
    BigDecimal handedOverToday,
    Discrepancy pendingDiscrepancy,
    List<Handover> recentHandovers) {

  public record Discrepancy(String kind, BigDecimal amount, String movementNo, LocalDate date) {}

  public record Handover(
      String movementNo,
      LocalDate date,
      BigDecimal amount,
      BigDecimal expectedAmount,
      String status) {}
}
