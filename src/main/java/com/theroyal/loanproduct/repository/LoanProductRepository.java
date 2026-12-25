package com.theroyal.loanproduct.repository;

import com.theroyal.loanproduct.entity.LoanProduct;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface LoanProductRepository
    extends JpaRepository<LoanProduct, Long>, JpaSpecificationExecutor<LoanProduct> {

  Optional<LoanProduct> findByPublicId(UUID publicId);

  Optional<LoanProduct> findByCode(String code);

  boolean existsByCode(String code);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select p from LoanProduct p where p.publicId = :publicId")
  Optional<LoanProduct> findByPublicIdForUpdate(@Param("publicId") UUID publicId);
}
