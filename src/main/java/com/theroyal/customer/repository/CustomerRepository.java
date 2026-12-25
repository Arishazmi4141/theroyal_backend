package com.theroyal.customer.repository;

import com.theroyal.customer.entity.Customer;
import jakarta.persistence.LockModeType;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface CustomerRepository
    extends JpaRepository<Customer, Long>, JpaSpecificationExecutor<Customer> {

  Optional<Customer> findByPublicId(UUID publicId);

  /** True while the customer has a loan in status ACTIVE (any type). */
  @Query(
      value =
          "SELECT EXISTS (SELECT 1 FROM loan_accounts WHERE customer_id = :id AND status = 'ACTIVE')",
      nativeQuery = true)
  boolean hasActiveLoan(@Param("id") Long customerId);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select c from Customer c where c.publicId = :publicId")
  Optional<Customer> findByPublicIdForUpdate(@Param("publicId") UUID publicId);

  /** Locks in id order so two bulk operations cannot deadlock. */
  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select c from Customer c where c.publicId in :publicIds order by c.id")
  List<Customer> findAllByPublicIdForUpdate(@Param("publicIds") Collection<UUID> publicIds);
}
