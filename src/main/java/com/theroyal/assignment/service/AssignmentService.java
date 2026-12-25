package com.theroyal.assignment.service;

import com.theroyal.assignment.dto.AssignmentResponse;
import com.theroyal.assignment.dto.BulkAssignResponse;
import com.theroyal.assignment.entity.Assignment;
import com.theroyal.assignment.repository.AssignmentRepository;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.customer.entity.Customer;
import com.theroyal.customer.repository.CustomerRepository;
import com.theroyal.employee.entity.Employee;
import com.theroyal.employee.repository.EmployeeRepository;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import java.time.LocalDate;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Collector assignments (EMP-06, D-18): one current collector per customer; changing it ends the
 * old period (kept as history) and starts a new one on today's business date. The customer row is
 * locked first, so two admins cannot assign the same customer at once.
 */
@Service
public class AssignmentService {

  private final AssignmentRepository assignments;
  private final CustomerRepository customers;
  private final EmployeeRepository employees;
  private final AuditService audit;
  private final BusinessTime time;

  public AssignmentService(
      AssignmentRepository assignments,
      CustomerRepository customers,
      EmployeeRepository employees,
      AuditService audit,
      BusinessTime time) {
    this.assignments = assignments;
    this.customers = customers;
    this.employees = employees;
    this.audit = audit;
    this.time = time;
  }

  /** Assign, reassign, or (employeeId null) unassign one customer. */
  @Transactional
  public Optional<AssignmentResponse> assign(
      UUID customerId, UUID employeeId, String reason, AuthenticatedUser actor, ClientInfo client) {
    Customer customer =
        customers
            .findByPublicIdForUpdate(customerId)
            .orElseThrow(() -> new NotFoundException("Customer"));
    Employee target = employeeId == null ? null : activeEmployee(employeeId, "employeeId");
    change(customer, target, Texts.clean(reason), actor.userId(), client);
    return assignments.findCurrentByCustomerId(customer.getId()).map(AssignmentResponse::of);
  }

  @Transactional
  public BulkAssignResponse assignMany(
      List<UUID> customerIds,
      UUID employeeId,
      String reason,
      AuthenticatedUser actor,
      ClientInfo client) {
    Employee target = activeEmployee(employeeId, "employeeId");
    Set<UUID> distinct = new LinkedHashSet<>(customerIds);
    List<Customer> locked = customers.findAllByPublicIdForUpdate(distinct);
    if (locked.size() != distinct.size()) {
      throw ValidationFailedException.of("customerIds", "contains customers that do not exist");
    }
    int changed = 0;
    for (Customer customer : locked) {
      if (change(customer, target, Texts.clean(reason), actor.userId(), client)) {
        changed++;
      }
    }
    return new BulkAssignResponse(changed, locked.size() - changed);
  }

  /**
   * Moves every current customer of {@code from} to {@code to} (employee deactivation). Runs in the
   * caller's transaction.
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public int moveAll(Employee from, Employee to, String reason, long actorId, ClientInfo client) {
    List<UUID> ids =
        assignments.findCurrentByEmployeeId(from.getId()).stream()
            .map(a -> a.getCustomer().getPublicId())
            .toList();
    if (ids.isEmpty()) {
      return 0;
    }
    int moved = 0;
    for (Customer customer : customers.findAllByPublicIdForUpdate(ids)) {
      if (change(customer, to, reason, actorId, client)) {
        moved++;
      }
    }
    return moved;
  }

  /**
   * Makes {@code target} (or nobody) the current collector of a locked customer.
   *
   * @return false when nothing had to change
   */
  @Transactional(propagation = Propagation.MANDATORY)
  public boolean change(
      Customer customer, Employee target, String reason, long actorId, ClientInfo client) {
    Optional<Assignment> current = assignments.findCurrentByCustomerId(customer.getId());
    Employee previous = current.map(Assignment::getEmployee).orElse(null);
    if (previous == null && target == null) {
      return false;
    }
    if (previous != null && target != null && previous.getId().equals(target.getId())) {
      return false;
    }
    LocalDate today = time.today();
    current.ifPresent(a -> a.end(today, actorId, reason));
    // The UPDATE must reach the database before the INSERT: only one current row per customer.
    assignments.flush();
    if (target != null) {
      assignments.save(new Assignment(target, customer, today, actorId, reason));
    }
    Map<String, Object> before = new LinkedHashMap<>();
    before.put("collector", previous == null ? null : previous.getEmployeeCode());
    Map<String, Object> after = new LinkedHashMap<>();
    after.put("collector", target == null ? null : target.getEmployeeCode());
    after.put("reason", reason);
    audit.record(
        AuditEntry.of(AuditAction.ASSIGNMENT_CHANGED)
            .actor(actorId, null)
            .entity("CUSTOMER", customer.getPublicId().toString())
            .before(before)
            .after(after)
            .client(client)
            .build());
    return true;
  }

  /** Current collector per customer id (customers without one are absent). */
  @Transactional(readOnly = true)
  public Map<Long, Employee> currentCollectors(Collection<Long> customerIds) {
    Map<Long, Employee> result = new HashMap<>();
    if (customerIds.isEmpty()) {
      return result;
    }
    for (Assignment a : assignments.findCurrentByCustomerIds(customerIds)) {
      result.put(a.getCustomer().getId(), a.getEmployee());
    }
    return result;
  }

  @Transactional(readOnly = true)
  public Map<Long, Long> currentCounts(Collection<Long> employeeIds) {
    Map<Long, Long> result = new HashMap<>();
    if (!employeeIds.isEmpty()) {
      for (Object[] row : assignments.countCurrentByEmployeeIds(employeeIds)) {
        result.put((Long) row[0], (Long) row[1]);
      }
    }
    return result;
  }

  @Transactional(readOnly = true)
  public List<AssignmentResponse> customerHistory(UUID customerId) {
    Customer customer =
        customers.findByPublicId(customerId).orElseThrow(() -> new NotFoundException("Customer"));
    return assignments.findHistoryByCustomerId(customer.getId()).stream()
        .map(AssignmentResponse::of)
        .toList();
  }

  @Transactional(readOnly = true)
  public List<AssignmentResponse> employeeAssignments(UUID employeeId, boolean currentOnly) {
    Employee employee =
        employees.findByPublicId(employeeId).orElseThrow(() -> new NotFoundException("Employee"));
    List<Assignment> rows =
        currentOnly
            ? assignments.findCurrentByEmployeeId(employee.getId())
            : assignments.findHistoryByEmployeeId(employee.getId());
    return rows.stream().map(AssignmentResponse::of).toList();
  }

  /** An active employee chosen in a request, or a field error / 422 naming the field. */
  @Transactional(propagation = Propagation.SUPPORTS)
  public Employee activeEmployee(UUID employeeId, String field) {
    Employee employee =
        employees
            .findByPublicId(employeeId)
            .orElseThrow(() -> ValidationFailedException.of(field, "does not match an employee"));
    if (!employee.isActive()) {
      throw new BusinessRuleException(
          "EMPLOYEE_INACTIVE", "This employee is inactive and cannot be given customers");
    }
    return employee;
  }
}
