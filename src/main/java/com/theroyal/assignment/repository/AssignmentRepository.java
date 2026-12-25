package com.theroyal.assignment.repository;

import com.theroyal.assignment.entity.Assignment;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

public interface AssignmentRepository extends JpaRepository<Assignment, Long> {

  @Query(
      "select a from Assignment a join fetch a.employee where a.customer.id = :customerId"
          + " and a.validTo is null")
  Optional<Assignment> findCurrentByCustomerId(@Param("customerId") Long customerId);

  @Query(
      "select a from Assignment a join fetch a.employee where a.customer.id in :customerIds"
          + " and a.validTo is null")
  List<Assignment> findCurrentByCustomerIds(@Param("customerIds") Collection<Long> customerIds);

  @Query(
      "select a from Assignment a join fetch a.customer where a.employee.id = :employeeId"
          + " and a.validTo is null order by a.customer.customerRef")
  List<Assignment> findCurrentByEmployeeId(@Param("employeeId") Long employeeId);

  @Query(
      "select a from Assignment a join fetch a.customer where a.employee.id = :employeeId"
          + " order by a.validFrom desc, a.id desc")
  List<Assignment> findHistoryByEmployeeId(@Param("employeeId") Long employeeId);

  @Query(
      "select a from Assignment a join fetch a.employee where a.customer.id = :customerId"
          + " order by a.validFrom desc, a.id desc")
  List<Assignment> findHistoryByCustomerId(@Param("customerId") Long customerId);

  @Query(
      "select a.employee.id, count(a) from Assignment a where a.validTo is null"
          + " and a.employee.id in :employeeIds group by a.employee.id")
  List<Object[]> countCurrentByEmployeeIds(@Param("employeeIds") Collection<Long> employeeIds);

  @Query(
      "select count(a) > 0 from Assignment a where a.employee.id = :employeeId"
          + " and a.customer.id = :customerId and a.validTo is null")
  boolean isCurrentlyAssigned(
      @Param("employeeId") Long employeeId, @Param("customerId") Long customerId);
}
