package com.theroyal.collection.service;

import com.theroyal.loan.calculation.InstallmentSnapshot;
import com.theroyal.loan.calculation.InstallmentStatusRules;
import com.theroyal.loan.calculation.LoanPosition;
import com.theroyal.loan.entity.Installment;
import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.repository.LoanAccountRepository;
import com.theroyal.loan.service.LoanQueryService;
import com.theroyal.loan.service.LoanQueryService.LoanState;
import java.time.LocalDate;
import java.util.Collection;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * After money moves, recomputes the loan from its installments and payments and stores the figures
 * used by lists (D-58): the loan's balance cache and the status of the touched installments.
 */
@Component
public class LoanCacheRefresher {

  /** The loan's state and position right after the change. */
  public record Refreshed(LoanState state, LoanPosition position) {}

  private final LoanAccountRepository loans;
  private final LoanQueryService loanQueries;

  public LoanCacheRefresher(LoanAccountRepository loans, LoanQueryService loanQueries) {
    this.loans = loans;
    this.loanQueries = loanQueries;
  }

  @Transactional(propagation = Propagation.MANDATORY)
  public Refreshed refresh(
      LoanAccount loan, Collection<Long> touchedInstallmentIds, LocalDate today) {
    loans.flush();
    LoanState state = loanQueries.state(loan);
    LoanPosition position = loanQueries.position(state, today);
    loan.cachePosition(position);
    Map<Long, Installment> rows =
        state.rows().stream().collect(Collectors.toMap(Installment::getId, Function.identity()));
    for (InstallmentSnapshot s : state.snapshots()) {
      if (touchedInstallmentIds.contains(s.id())) {
        rows.get(s.id())
            .cacheStatus(InstallmentStatusRules.evaluate(s, today, loan.getGraceDays()).status());
      }
    }
    loans.flush();
    return new Refreshed(state, position);
  }
}
