package com.theroyal.loan.photo;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LoanDisbursementPhotoRepository
    extends JpaRepository<LoanDisbursementPhoto, Long> {

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from LoanDisbursementPhoto p where p.loanId = :loanId")
  Optional<LoanDisbursementPhoto> findForUpdate(@Param("loanId") Long loanId);
}
