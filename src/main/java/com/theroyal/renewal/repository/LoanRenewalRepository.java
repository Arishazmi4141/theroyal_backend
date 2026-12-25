package com.theroyal.renewal.repository;

import com.theroyal.renewal.entity.LoanRenewal;
import com.theroyal.renewal.entity.RenewalMode;
import java.time.LocalDate;
import java.util.Optional;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LoanRenewalRepository extends JpaRepository<LoanRenewal, Long> {

  boolean existsByOldLoanId(Long oldLoanId);

  Optional<LoanRenewal> findByOldLoanId(Long oldLoanId);

  Optional<LoanRenewal> findByNewLoanId(Long newLoanId);

  @Query(
      "select r from LoanRenewal r where r.renewalDate >= :from and r.renewalDate <= :to"
          + " and (:mode is null or r.mode = :mode)"
          + " and (:loanId is null or r.oldLoanId = :loanId or r.newLoanId = :loanId)"
          + " and (:customerId is null or r.oldLoanId in"
          + " (select l.id from LoanAccount l where l.customerId = :customerId))")
  Page<LoanRenewal> search(
      @Param("from") LocalDate from,
      @Param("to") LocalDate to,
      @Param("mode") RenewalMode mode,
      @Param("loanId") Long loanId,
      @Param("customerId") Long customerId,
      Pageable pageable);
}
