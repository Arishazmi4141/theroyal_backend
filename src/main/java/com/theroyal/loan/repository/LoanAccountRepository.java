package com.theroyal.loan.repository;

import com.theroyal.loan.entity.LoanAccount;
import com.theroyal.loan.entity.LoanStatus;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LoanAccountRepository
    extends JpaRepository<LoanAccount, Long>, JpaSpecificationExecutor<LoanAccount> {

  Optional<LoanAccount> findByLoanNumber(String loanNumber);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select l from LoanAccount l where l.loanNumber = :loanNumber")
  Optional<LoanAccount> findByLoanNumberForUpdate(@Param("loanNumber") String loanNumber);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select l from LoanAccount l where l.id = :id")
  Optional<LoanAccount> findByIdForUpdate(@Param("id") Long id);

  List<LoanAccount> findByCustomerIdAndStatus(Long customerId, LoanStatus status);

  List<LoanAccount> findByIdIn(Collection<Long> ids);

  /** Locks several loans, always in id order so two lockers never wait on each other. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select l from LoanAccount l where l.id in :ids order by l.id")
  List<LoanAccount> findByIdInForUpdate(@Param("ids") Collection<Long> ids);
}
