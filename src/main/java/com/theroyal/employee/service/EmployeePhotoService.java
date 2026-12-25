package com.theroyal.employee.service;

import com.theroyal.audit.AuditAction;
import com.theroyal.audit.service.AuditEntry;
import com.theroyal.audit.service.AuditService;
import com.theroyal.common.error.NotFoundException;
import com.theroyal.employee.entity.Employee;
import com.theroyal.employee.repository.EmployeeRepository;
import com.theroyal.photo.PhotoService;
import com.theroyal.photo.dto.PhotoLink;
import com.theroyal.security.AuthenticatedUser;
import com.theroyal.security.ClientInfo;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

/**
 * Employee photos (A-06/A-08, E-13; Q-26): the admin uploads or removes; each user sees their own.
 */
@Service
public class EmployeePhotoService {

  private static final String ENTITY = "EMPLOYEE";

  private final EmployeeRepository employees;
  private final PhotoService photos;
  private final AuditService audit;

  public EmployeePhotoService(
      EmployeeRepository employees, PhotoService photos, AuditService audit) {
    this.employees = employees;
    this.photos = photos;
    this.audit = audit;
  }

  @Transactional
  public PhotoLink upload(UUID id, MultipartFile file, AuthenticatedUser me, ClientInfo client) {
    byte[] bytes = photos.read(file);
    Employee employee = lock(id);
    String replaced = employee.getPhotoKey();
    PhotoService.Stored stored =
        photos.store(PhotoService.Owner.EMPLOYEE, employee.getPublicId(), bytes, replaced);
    employee.changePhoto(stored.key(), me.userId());
    Map<String, Object> after = new LinkedHashMap<>();
    after.put("width", stored.width());
    after.put("height", stored.height());
    after.put("bytes", stored.bytes());
    after.put("replacedEarlierPhoto", replaced != null);
    audit.record(
        AuditEntry.of(AuditAction.EMPLOYEE_PHOTO_UPDATED)
            .actor(me.userId(), me.role())
            .entity(ENTITY, id.toString())
            .after(after)
            .client(client)
            .build());
    return photos.link(stored.key());
  }

  @Transactional
  public void remove(UUID id, AuthenticatedUser me, ClientInfo client) {
    Employee employee = lock(id);
    String key = employee.getPhotoKey();
    if (key == null) {
      throw new NotFoundException("Employee photo");
    }
    photos.discard(key);
    employee.changePhoto(null, me.userId());
    audit.record(
        AuditEntry.of(AuditAction.EMPLOYEE_PHOTO_REMOVED)
            .actor(me.userId(), me.role())
            .entity(ENTITY, id.toString())
            .client(client)
            .build());
  }

  @Transactional(readOnly = true)
  public PhotoLink link(UUID id) {
    return linkOf(
        employees.findByPublicId(id).orElseThrow(() -> new NotFoundException("Employee")));
  }

  /** The caller's own photo; 404 for users without an employee record or photo. */
  @Transactional(readOnly = true)
  public PhotoLink mine(AuthenticatedUser me) {
    return linkOf(
        employees.findByUserId(me.userId()).orElseThrow(() -> new NotFoundException("Photo")));
  }

  private PhotoLink linkOf(Employee employee) {
    if (employee.getPhotoKey() == null) {
      throw new NotFoundException("Employee photo");
    }
    return photos.link(employee.getPhotoKey());
  }

  private Employee lock(UUID id) {
    return employees
        .findByPublicIdForUpdate(id)
        .orElseThrow(() -> new NotFoundException("Employee"));
  }
}
