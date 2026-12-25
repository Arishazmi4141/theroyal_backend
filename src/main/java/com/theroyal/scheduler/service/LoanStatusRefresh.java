package com.theroyal.scheduler.service;

import com.theroyal.loan.calculation.DelinquencyState;
import com.theroyal.loan.calculation.InstallmentSnapshot;
import com.theroyal.loan.calculation.InstallmentStatus;
import com.theroyal.loan.calculation.InstallmentStatusRules;
import com.theroyal.loan.calculation.LoanPosition;
import com.theroyal.loan.calculation.LoanType;
import com.theroyal.loan.entity.Installment;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.entity.LoanStatus;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.loan.service.LoanQueryService.LoanState;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Step 1 of the nightly job (docs/03 §4): recomputes ACTIVE loans for the new business date and
 * stores the cached position (arrears, DPD, delinquency, projected completion) and installment
 * statuses (MISSED / OVERDUE) that lists and reports read (D-58). It never posts money.
 */
@Component
public class LoanStatusRefresh {

  /**
   * One refreshed loan.
   *
   * @param changed arrears, DPD, delinquency or projected completion differ from the cached values
   */
  public record Change(
      long loanId,
      String loanNumber,
      LoanType type,
      DelinquencyState before,
      DelinquencyState after,
      boolean changed) {

    /** In arrears now, and was neither in arrears nor past maturity before. */
    public boolean becameOverdue() {
      return after == DelinquencyState.IN_ARREARS
          && before != DelinquencyState.IN_ARREARS
          && before != DelinquencyState.PAST_MATURITY;
    }

    /** Past its contract end date with a balance, for the first time. */
    public boolean becamePastMaturity() {
      return after == DelinquencyState.PAST_MATURITY && before != DelinquencyState.PAST_MATURITY;
    }
  }

  private final LoanAccountRepository loans;
  private final LoanQueryService loanQueries;
  private final JdbcTemplate jdbc;

  public LoanStatusRefresh(
      LoanAccountRepository loans, LoanQueryService loanQueries, JdbcTemplate jdbc) {
    this.loans = loans;
    this.loanQueries = loanQueries;
    this.jdbc = jdbc;
  }

  @Transactional(readOnly = true)
  public List<Long> activeLoanIds() {
    return jdbc.queryForList(
        "SELECT id FROM loan_accounts WHERE status = 'ACTIVE' ORDER BY id", Long.class);
  }

  /**
   * Refreshes the given loans as of {@code day}. The loans are locked first, so a collection on the
   * same loan waits (or is waited for) and the cache always matches the committed payments.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public List<Change> refresh(Collection<Long> loanIds, LocalDate day) {
    List<LoanAccount> locked =
        loans.findByIdInForUpdate(loanIds).stream()
            .filter(l -> l.getStatus() == LoanStatus.ACTIVE)
            .toList();
    Map<Long, LoanState> states = loanQueries.states(locked);
    List<Change> changes = new ArrayList<>(locked.size());
    for (LoanAccount loan : locked) {
      LoanState state = states.get(loan.getId());
      Cached before = Cached.of(loan);
      LoanPosition position = loanQueries.position(state, day);
      loan.cachePosition(position);
      Map<Long, Installment> rows =
          state.rows().stream().collect(Collectors.toMap(Installment::getId, Function.identity()));
      for (InstallmentSnapshot s : state.snapshots()) {
        InstallmentStatus status =
            InstallmentStatusRules.evaluate(s, day, loan.getGraceDays()).status();
        Installment row = rows.get(s.id());
        if (row.getStatus() != status) {
          row.cacheStatus(status);
        }
      }
      changes.add(
          new Change(
              loan.getId(),
              loan.getLoanNumber(),
              loan.getLoanType(),
              before.delinquency(),
              loan.getDelinquencyState(),
              !before.equals(Cached.of(loan))));
    }
    loans.flush();
    return changes;
  }

  /**
   * The cached figures that matter to users (not the as-of date, which moves every day). Amounts
   * are compared by value ({@code stripTrailingZeros}), so 0 and 0.00 are equal.
   */
  private record Cached(
      BigDecimal arrears, int daysPastDue, DelinquencyState delinquency, LocalDate projected) {

    static Cached of(LoanAccount l) {
      BigDecimal arrears = l.getArrearsAmount();
      return new Cached(
          arrears == null ? null : arrears.stripTrailingZeros(),
          l.getDaysPastDue(),
          l.getDelinquencyState(),
          l.getProjectedCompletionDate());
    }
  }
}
