package com.theroyal.loan.calculation;

import java.math.BigDecimal;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * "Reschedule for holiday" (spec §5.1, §9; D-51): moves the open installments a holiday added after
 * the schedule was made falls on. Nothing that is fully paid moves; a moved installment is
 * superseded (its allocations stay) and replaced by one for what was still open on it, keeping its
 * {@code seq}.
 *
 * <ul>
 *   <li>Daily: when an open installment is due on the holiday, every open installment from the
 *       holiday on moves, in order, to the next free collection days (a collection day that is not
 *       a holiday and holds no fully paid installment). The contract end extends accordingly.
 *   <li>Weekly and monthly: only the open installment on the holiday moves, to the next day that is
 *       not a holiday. It must stay before the next installment ({@link #NEXT_DUE_CONFLICT}
 *       otherwise: the loan is left as it is).
 * </ul>
 */
public final class HolidayShift {

  public static final String NEXT_DUE_CONFLICT = "NEXT_DUE_CONFLICT";

  /** Far enough for any real schedule; stops a runaway search. */
  private static final int MAX_DAYS = 20_000;

  /** One installment moved: superseded {@code installmentId}, replaced on {@code newDate}. */
  public record Move(
      long installmentId, int seq, LocalDate oldDate, LocalDate newDate, BigDecimal amount) {}

  /**
   * @param conflict null, or {@link #NEXT_DUE_CONFLICT} when the loan cannot be moved
   * @param expectedEndDate the latest live due date after the moves
   * @param lastInstallmentAmount the amount due on that date when a moved installment is the last
   *     one, else null (the contract's last amount stays)
   */
  public record Result(
      List<Move> moves,
      String conflict,
      LocalDate expectedEndDate,
      BigDecimal lastInstallmentAmount) {

    public BigDecimal movedTotal() {
      return moves.stream().map(Move::amount).reduce(Amounts.ZERO, BigDecimal::add);
    }
  }

  private HolidayShift() {}

  /**
   * @param holiday the new holiday
   * @param holidays every holiday from the holiday on (the holiday included)
   * @param collectionDays the loan's collection days (daily loans)
   * @return empty when the loan has no open installment due on the holiday
   */
  public static Optional<Result> calculate(
      List<InstallmentSnapshot> installments,
      LoanType loanType,
      Set<DayOfWeek> collectionDays,
      LocalDate holiday,
      Set<LocalDate> holidays) {
    List<InstallmentSnapshot> live =
        installments.stream()
            .filter(i -> !i.superseded())
            .sorted(
                Comparator.comparing(InstallmentSnapshot::dueDate)
                    .thenComparingInt(InstallmentSnapshot::seq))
            .toList();
    boolean affected =
        live.stream().anyMatch(i -> i.dueDate().equals(holiday) && i.remaining().signum() > 0);
    if (!affected) {
      return Optional.empty();
    }
    Set<LocalDate> closed = new HashSet<>(holidays);
    closed.add(holiday);
    List<Move> moves = new ArrayList<>();
    String conflict = null;
    if (loanType == LoanType.DAILY) {
      Set<LocalDate> taken = new HashSet<>();
      List<InstallmentSnapshot> open = new ArrayList<>();
      for (InstallmentSnapshot i : live) {
        if (i.dueDate().isBefore(holiday)) {
          continue;
        }
        if (i.remaining().signum() > 0) {
          open.add(i);
        } else {
          taken.add(i.dueDate());
        }
      }
      LocalDate day = holiday;
      int steps = 0;
      for (InstallmentSnapshot i : open) {
        while (!collectionDays.contains(day.getDayOfWeek())
            || closed.contains(day)
            || taken.contains(day)) {
          day = day.plusDays(1);
          if (++steps > MAX_DAYS) {
            throw new IllegalStateException("no free collection day found");
          }
        }
        if (!day.equals(i.dueDate())) {
          moves.add(new Move(i.id(), i.seq(), i.dueDate(), day, i.remaining()));
        }
        day = day.plusDays(1);
      }
    } else {
      for (InstallmentSnapshot i : live) {
        if (!i.dueDate().equals(holiday) || i.remaining().signum() <= 0) {
          continue;
        }
        LocalDate day = holiday.plusDays(1);
        while (closed.contains(day)) {
          day = day.plusDays(1);
        }
        LocalDate target = day;
        boolean clash =
            live.stream()
                .anyMatch(o -> o.dueDate().isAfter(holiday) && !o.dueDate().isAfter(target));
        if (clash) {
          conflict = NEXT_DUE_CONFLICT;
          moves.clear();
          break;
        }
        moves.add(new Move(i.id(), i.seq(), i.dueDate(), target, i.remaining()));
      }
    }

    Map<Long, LocalDate> dates = new HashMap<>();
    Map<Long, BigDecimal> amounts = new HashMap<>();
    for (InstallmentSnapshot i : live) {
      dates.put(i.id(), i.dueDate());
    }
    for (Move m : moves) {
      dates.put(m.installmentId(), m.newDate());
      amounts.put(m.installmentId(), m.amount());
    }
    long lastId =
        dates.entrySet().stream()
            .max(Map.Entry.<Long, LocalDate>comparingByValue())
            .orElseThrow()
            .getKey();
    return Optional.of(
        new Result(List.copyOf(moves), conflict, dates.get(lastId), amounts.get(lastId)));
  }
}
