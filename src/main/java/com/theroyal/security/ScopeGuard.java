package com.theroyal.security;

import com.theroyal.assignment.repository.AssignmentRepository;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.customer.entity.Customer;
import com.theroyal.customer.repository.CustomerRepository;
import com.theroyal.employee.repository.EmployeeRepository;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Data-scope checks for employee-reachable reads and writes (docs/04 §1): a customer is in scope
 * only while the caller has the current assignment. IDs from the client are never trusted.
 */
@Component
public class ScopeGuard {

  private final EmployeeRepository employees;
  private final AssignmentRepository assignments;
  private final CustomerRepository customers;
  private final AuditService audit;

  public ScopeGuard(
      EmployeeRepository employees,
      AssignmentRepository assignments,
      CustomerRepository customers,
      AuditService audit) {
    this.employees = employees;
    this.assignments = assignments;
    this.customers = customers;
    this.audit = audit;
  }

  /** The caller's employee id, if the caller is an employee. */
  public Optional<Long> employeeIdOf(AuthenticatedUser me) {
    return employees.findIdByUserId(me.userId());
  }

  /**
   * @throws ScopeDeniedException (404) when the customer exists but is not assigned to the caller
   */
  @Transactional(propagation = Propagation.MANDATORY, noRollbackFor = ScopeDeniedException.class)
  public Customer requireAssignedCustomer(
      AuthenticatedUser me, UUID customerPublicId, ClientInfo client) {
    Customer customer =
        customers
            .findByPublicId(customerPublicId)
            .orElseThrow(() -> new NotFoundException("Customer"));
    Long employeeId = employeeIdOf(me).orElse(null);
    if (employeeId == null || !assignments.isCurrentlyAssigned(employeeId, customer.getId())) {
      audit.record(
          AuditEntry.of(AuditAction.ACCESS_DENIED_SCOPE)
              .actor(me.userId(), me.role())
              .entity("CUSTOMER", customer.getPublicId().toString())
              .after(Map.of("reason", "NOT_ASSIGNED"))
              .client(client)
              .build());
      throw new ScopeDeniedException("Customer");
    }
    return customer;
  }
}
