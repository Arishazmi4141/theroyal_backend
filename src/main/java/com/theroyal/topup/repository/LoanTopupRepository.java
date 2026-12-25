package com.theroyal.topup.repository;

import com.theroyal.topup.entity.LoanTopup;
import com.theroyal.topup.entity.TopupStatus;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LoanTopupRepository extends JpaRepository<LoanTopup, Long> {

  Optional<LoanTopup> findByPublicId(UUID publicId);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select t from LoanTopup t where t.publicId = :id")
  Optional<LoanTopup> findByPublicIdForUpdate(@Param("id") UUID publicId);

  @Query("select t.loanId from LoanTopup t where t.publicId = :id")
  Optional<Long> findLoanIdByPublicId(@Param("id") UUID publicId);

  List<LoanTopup> findByLoanIdAndStatusIn(Long loanId, Collection<TopupStatus> statuses);

  @Query(
      "select t from LoanTopup t where (:status is null or t.status = :status)"
          + " and (:loanId is null or t.loanId = :loanId)"
          + " and (:customerId is null or t.loanId in"
          + " (select l.id from LoanAccount l where l.customerId = :customerId))")
  Page<LoanTopup> search(
      @Param("status") TopupStatus status,
      @Param("loanId") Long loanId,
      @Param("customerId") Long customerId,
      Pageable pageable);

  List<LoanTopup> findByRequestedByOrderByRequestedAtDesc(Long userId);
}
