package com.theroyal.profile;

import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.common.error.ValidationFailedException;
import com.theroyal.common.text.Mobiles;
import com.theroyal.common.text.Texts;
import com.theroyal.employee.entity.Employee;
import com.theroyal.employee.repository.EmployeeRepository;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import com.theroyal.user.entity.User;
import com.theroyal.user.repository.UserRepository;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** "My profile" (A-30, E-13): the caller's own name and mobile; employee record kept in step. */
@Service
public class ProfileService {

  private final UserRepository users;
  private final EmployeeRepository employees;
  private final AuditService audit;

  public ProfileService(UserRepository users, EmployeeRepository employees, AuditService audit) {
    this.users = users;
    this.employees = employees;
    this.audit = audit;
  }

  @Transactional
  public void update(AuthenticatedUser me, UpdateProfileRequest r, ClientInfo client) {
    User user =
        users.findByIdForUpdate(me.userId()).orElseThrow(() -> new NotFoundException("User"));
    Optional<Employee> employee = employees.findByUserId(user.getId());
    String name = Texts.clean(r.fullName());
    if (name == null) {
      throw ValidationFailedException.of("fullName", "is required");
    }
    String mobile = Mobiles.normalize(r.mobile(), "mobile", employee.isPresent());
    Map<String, Object> before = new LinkedHashMap<>();
    before.put("fullName", user.getFullName());
    before.put("mobile", user.getMobile());
    user.updateProfile(name, mobile, user.getId());
    employee.ifPresent(e -> e.updateContact(name, mobile, user.getId()));
    Map<String, Object> after = new LinkedHashMap<>();
    after.put("fullName", name);
    after.put("mobile", mobile);
    audit.record(
        AuditEntry.of(AuditAction.PROFILE_UPDATED)
            .actor(me.userId(), me.role())
            .entity("USER", user.getPublicId().toString())
            .before(before)
            .after(after)
            .client(client)
            .build());
  }
}
