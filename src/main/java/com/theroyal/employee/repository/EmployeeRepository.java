package com.theroyal.employee.repository;

import com.theroyal.employee.entity.Employee;
import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.JpaSpecificationExecutor;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface EmployeeRepository
    extends JpaRepository<Employee, Long>, JpaSpecificationExecutor<Employee> {

  @Query(
      "select e from Employee e join fetch e.user u join fetch u.role where e.publicId = :publicId")
  Optional<Employee> findByPublicId(@Param("publicId") UUID publicId);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("select e from Employee e where e.publicId = :publicId")
  Optional<Employee> findByPublicIdForUpdate(@Param("publicId") UUID publicId);

  Optional<Employee> findByUserId(Long userId);

  @Query("select e.id from Employee e where e.user.id = :userId")
  Optional<Long> findIdByUserId(@Param("userId") Long userId);
}
