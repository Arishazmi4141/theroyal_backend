package com.theroyal.collection.repository;

import com.theroyal.collection.entity.RequestStatus;
import com.theroyal.collection.entity.ReversalRequest;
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

public interface ReversalRequestRepository extends JpaRepository<ReversalRequest, Long> {

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select r from ReversalRequest r where r.publicId = :id")
  Optional<ReversalRequest> findByPublicIdForUpdate(@Param("id") UUID publicId);

  @Query("select r.paymentId from ReversalRequest r where r.publicId = :id")
  Optional<Long> findPaymentIdByPublicId(@Param("id") UUID publicId);

  Optional<ReversalRequest> findByPaymentIdAndStatus(Long paymentId, RequestStatus status);

  List<ReversalRequest> findByPaymentIdIn(Collection<Long> paymentIds);

  Page<ReversalRequest> findByStatus(RequestStatus status, Pageable pageable);

  List<ReversalRequest> findByRequestedByOrderByRequestedAtDesc(Long userId);
}
