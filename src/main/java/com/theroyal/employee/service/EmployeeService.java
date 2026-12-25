package com.theroyal.employee.service;

import com.theroyal.assignment.service.AssignmentService;
import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditQueryService;
import com.theroyal.audit.service.AuditService;
import com.theroyal.audit.service.Changes;
import com.theroyal.auth.dto.ResetLinkResponse;
import com.theroyal.auth.service.AccountService;
import com.theroyal.auth.service.PasswordResetService;
import com.theroyal.common.error.BusinessRuleException;
import com.theroyal.common.error.ConflictException;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.numbering.NumberSequenceService;
import com.theroyal.common.text.Mobiles;
import com.theroyal.common.text.Texts;
import com.theroyal.common.time.BusinessTime;
import com.theroyal.employee.dto.CreateEmployeeRequest;
import com.theroyal.employee.dto.DeactivateEmployeeRequest;
import com.theroyal.employee.dto.EmployeeCreatedResponse;
import com.theroyal.employee.dto.EmployeeListItem;
import com.theroyal.employee.dto.EmployeeResponse;
import com.theroyal.employee.dto.TemporaryPasswordResponse;
import com.theroyal.employee.dto.UpdateEmployeeRequest;
import com.theroyal.employee.dto.UsernameAvailability;
import com.theroyal.employee.entity.Employee;
import com.theroyal.employee.entity.EmployeeStatus;
import com.theroyal.employee.repository.EmployeeRepository;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.user.Usernames;
import com.theroyal.user.entity.Role;
import com.theroyal.user.entity.User;
import jakarta.persistence.criteria.Join;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.domain.Specification;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Employee management (EMP-01…06): admin only, every change audited. */
@Service
public class EmployeeService {

  public static final Map<String, String> SORT_FIELDS =
      Map.of(
          "employeeCode", "employeeCode",
          "fullName", "fullName",
          "joiningDate", "joiningDate",
          "status", "status");

  private static final String ENTITY = "EMPLOYEE";

  private final EmployeeRepository employees;
  private final AssignmentService assignments;
  private final AccountService accounts;
  private final PasswordResetService passwordReset;
  private final NumberSequenceService numbers;
  private final AuditService audit;
  private final BusinessTime time;

  public EmployeeService(
      EmployeeRepository employees,
      AssignmentService assignments,
      AccountService accounts,
      PasswordResetService passwordReset,
      NumberSequenceService numbers,
      AuditService audit,
      BusinessTime time) {
    this.employees = employees;
    this.assignments = assignments;
    this.accounts = accounts;
    this.passwordReset = passwordReset;
    this.numbers = numbers;
    this.audit = audit;
    this.time = time;
  }

  // ------------------------------------------------------------------ reads

  @Transactional(readOnly = true)
  public Page<EmployeeListItem> list(String q, EmployeeStatus status, Pageable pageable) {
    Specification<Employee> spec = (root, query, cb) -> cb.conjunction();
    if (status != null) {
      spec = spec.and((root, query, cb) -> cb.equal(root.get("status"), status));
    }
    String term = Texts.clean(q);
    if (term != null) {
      String like = Texts.likeContains(term.toLowerCase(Locale.ROOT));
      spec =
          spec.and((root, query, cb) -> {
            Join<Employee, User> user = root.join("user");
            return cb.or(
                cb.like(cb.lower(root.get("fullName")), like, '\\'),
                cb.like(cb.lower(root.get("employeeCode")), like, '\\'),
                cb.like(user.get("username"), like, '\\'),
                cb.like(root.get("mobile"), like, '\\'));
          });
    }
    Page<Employee> page = employees.findAll(spec, pageable);
    Map<Long, Long> counts =
        assignments.currentCounts(page.getContent().stream().map(Employee::getId).toList());
    return page.map(e ->
        new EmployeeListItem(
            e.getPublicId(),
            e.getEmployeeCode(),
            e.getFullName(),
            e.getMobile(),
            e.getUser().getUsername(),
            e.getStatus().name(),
            e.getJoiningDate(),
            e.getPhotoKey() != null,
            counts.getOrDefault(e.getId(), 0L),
            e.getUser().getLastLoginAt()));
  }

  @Transactional(readOnly = true)
  public EmployeeResponse get(UUID publicId) {
    return toResponse(load(publicId));
  }

  /** Who an employee is in the audit log: their user and employee ids (A-07 activity). */
  @Transactional(readOnly = true)
  public AuditQueryService.Involving auditSubject(UUID publicId) {
    Employee e = load(publicId);
    return new AuditQueryService.Involving(
        e.getUser().getId(), e.getUser().getPublicId().toString(), e.getPublicId().toString());
  }

  @Transactional(readOnly = true)
  public UsernameAvailability usernameAvailability(String raw) {
    return new UsernameAvailability(Usernames.normalize(raw), accounts.isUsernameAvailable(raw));
  }

  // ------------------------------------------------------------------ writes

  @Transactional
  public EmployeeCreatedResponse create(
      CreateEmployeeRequest r, AuthenticatedUser actor, ClientInfo client) {
    LocalDate joining = r.joiningDate() == null ? time.today() : r.joiningDate();
    Employee.Details details =
        details(r.fullName(), r.mobile(), r.altMobile(), r.address(), joining, r.notes());
    AccountService.CreatedLogin login =
        accounts.createLogin(
            r.username(), Role.EMPLOYEE, details.fullName(), details.mobile(), actor.userId());
    Employee employee =
        employees.save(
            Employee.create(
                login.user(),
                numbers.next(NumberSequenceService.EMPLOYEE),
                details,
                actor.userId()));
    Map<String, Object> after = employee.snapshot();
    after.put("username", login.user().getUsername());
    audit.record(
        AuditEntry.of(AuditAction.EMPLOYEE_CREATED)
            .actor(actor.userId(), actor.role())
            .entity(ENTITY, employee.getPublicId().toString())
            .after(after)
            .client(client)
            .build());
    return new EmployeeCreatedResponse(
        toResponse(employee), login.user().getUsername(), login.temporaryPassword());
  }

  @Transactional
  public EmployeeResponse update(
      UUID publicId, UpdateEmployeeRequest r, AuthenticatedUser actor, ClientInfo client) {
    Employee employee = loadForUpdate(publicId);
    if (r.version() != employee.getVersion()) {
      throw versionConflict();
    }
    Map<String, Object> before = employee.snapshot();
    Employee.Details details =
        details(r.fullName(), r.mobile(), r.altMobile(), r.address(), r.joiningDate(), r.notes());
    employee.update(details, actor.userId());
    employee.getUser().updateProfile(details.fullName(), details.mobile(), actor.userId());
    Changes changes = Changes.between(before, employee.snapshot());
    if (!changes.isEmpty()) {
      audit.record(
          AuditEntry.of(AuditAction.EMPLOYEE_UPDATED)
              .actor(actor.userId(), actor.role())
              .entity(ENTITY, employee.getPublicId().toString())
              .before(changes.before())
              .after(changes.after())
              .client(client)
              .build());
    }
    employees.flush();
    return toResponse(employee);
  }

  /**
   * Deactivation (EMP-03): sign-in refused and sessions end at once; collection history is kept.
   * Customers still assigned must be handed to an active colleague in the same step.
   */
  @Transactional
  public EmployeeResponse deactivate(
      UUID publicId, DeactivateEmployeeRequest r, AuthenticatedUser actor, ClientInfo client) {
    Employee employee = loadForUpdate(publicId);
    if (!employee.isActive()) {
      return toResponse(employee);
    }
    long assigned =
        assignments.currentCounts(List.of(employee.getId())).getOrDefault(employee.getId(), 0L);
    int moved = 0;
    Employee successor = null;
    String reason =
        Texts.clean(r == null ? null : r.reason()) == null
            ? "Collector " + employee.getEmployeeCode() + " deactivated"
            : Texts.clean(r.reason());
    if (assigned > 0) {
      if (r == null || r.reassignTo() == null) {
        throw new BusinessRuleException(
            "REASSIGNMENT_REQUIRED",
            "Choose who takes over this employee's "
                + assigned
                + " customer(s) before deactivating");
      }
      if (r.reassignTo().equals(employee.getPublicId())) {
        throw ValidationFailedException.of("reassignTo", "must be a different employee");
      }
      successor = assignments.activeEmployee(r.reassignTo(), "reassignTo");
      moved = assignments.moveAll(employee, successor, reason, actor.userId(), client);
    }
    employee.deactivate(actor.userId());
    accounts.deactivate(employee.getUser(), actor.userId());
    Map<String, Object> after = new LinkedHashMap<>();
    after.put("status", EmployeeStatus.INACTIVE.name());
    after.put("customersReassigned", moved);
    after.put("reassignedTo", successor == null ? null : successor.getEmployeeCode());
    audit.record(
        AuditEntry.of(AuditAction.EMPLOYEE_DEACTIVATED)
            .actor(actor.userId(), actor.role())
            .entity(ENTITY, employee.getPublicId().toString())
            .before(Map.of("status", EmployeeStatus.ACTIVE.name()))
            .after(after)
            .client(client)
            .build());
    employees.flush();
    return toResponse(employee);
  }

  @Transactional
  public EmployeeResponse activate(UUID publicId, AuthenticatedUser actor, ClientInfo client) {
    Employee employee = loadForUpdate(publicId);
    if (!employee.isActive()) {
      employee.activate(actor.userId());
      accounts.activate(employee.getUser(), actor.userId());
      audit.record(
          AuditEntry.of(AuditAction.EMPLOYEE_ACTIVATED)
              .actor(actor.userId(), actor.role())
              .entity(ENTITY, employee.getPublicId().toString())
              .before(Map.of("status", EmployeeStatus.INACTIVE.name()))
              .after(Map.of("status", EmployeeStatus.ACTIVE.name()))
              .client(client)
              .build());
      employees.flush();
    }
    return toResponse(employee);
  }

  /** EMP-04: new temporary password, shown once; sessions end; lock-out cleared. */
  @Transactional
  public TemporaryPasswordResponse resetPassword(
      UUID publicId, AuthenticatedUser actor, ClientInfo client) {
    Employee employee = loadForUpdate(publicId);
    String temporary = accounts.resetToTemporaryPassword(employee.getUser(), actor.userId());
    audit.record(
        AuditEntry.of(AuditAction.PASSWORD_RESET_BY_ADMIN)
            .actor(actor.userId(), actor.role())
            .entity(ENTITY, employee.getPublicId().toString())
            .client(client)
            .build());
    return new TemporaryPasswordResponse(employee.getUser().getUsername(), temporary);
  }

  /** One-time reset link (30 min) for an active employee (D-19). */
  @Transactional
  public ResetLinkResponse resetLink(UUID publicId, AuthenticatedUser actor, ClientInfo client) {
    Employee employee = loadForUpdate(publicId);
    if (!employee.isActive()) {
      throw new BusinessRuleException(
          "EMPLOYEE_INACTIVE", "Activate the employee before creating a reset link");
    }
    ResetLinkResponse link = passwordReset.createLink(employee.getUser(), actor.userId());
    audit.record(
        AuditEntry.of(AuditAction.PASSWORD_RESET_LINK_CREATED)
            .actor(actor.userId(), actor.role())
            .entity(ENTITY, employee.getPublicId().toString())
            .after(Map.of("expiresAt", link.expiresAt().toString()))
            .client(client)
            .build());
    return link;
  }

  // ------------------------------------------------------------------ helpers

  private Employee load(UUID publicId) {
    return employees.findByPublicId(publicId).orElseThrow(() -> new NotFoundException("Employee"));
  }

  private Employee loadForUpdate(UUID publicId) {
    employees
        .findByPublicIdForUpdate(publicId)
        .orElseThrow(() -> new NotFoundException("Employee"));
    return load(publicId);
  }

  private Employee.Details details(
      String fullName,
      String mobile,
      String altMobile,
      String address,
      LocalDate joiningDate,
      String notes) {
    String name = Texts.clean(fullName);
    if (name == null) {
      throw ValidationFailedException.of("fullName", "is required");
    }
    if (joiningDate.isAfter(time.today())) {
      throw ValidationFailedException.of("joiningDate", "cannot be in the future");
    }
    return new Employee.Details(
        name,
        Mobiles.normalize(mobile, "mobile", true),
        Mobiles.normalize(altMobile, "altMobile", false),
        Texts.clean(address),
        joiningDate,
        Texts.cleanMultiline(notes));
  }

  private EmployeeResponse toResponse(Employee e) {
    User user = e.getUser();
    return new EmployeeResponse(
        e.getPublicId(),
        e.getEmployeeCode(),
        user.getUsername(),
        e.getFullName(),
        e.getMobile(),
        e.getAltMobile(),
        e.getAddress(),
        e.getJoiningDate(),
        e.getStatus().name(),
        e.getNotes(),
        e.getPhotoKey() != null,
        assignments.currentCounts(List.of(e.getId())).getOrDefault(e.getId(), 0L),
        user.isMustChangePassword(),
        user.getLastLoginAt(),
        e.getVersion());
  }

  private static ConflictException versionConflict() {
    return new ConflictException(
        "VERSION_CONFLICT", "This record was changed by someone else. Reload and try again.");
  }
}
