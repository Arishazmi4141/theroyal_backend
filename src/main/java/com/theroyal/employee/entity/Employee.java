package com.theroyal.employee.entity;

import com.theroyal.user.entity.User;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OneToOne;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.UpdateTimestamp;

/** A field collector (1:1 with an EMPLOYEE login). */
@Entity
@Table(name = "employees")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Employee {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "public_id", nullable = false, unique = true, updatable = false)
  private UUID publicId;

  @OneToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "user_id", nullable = false, unique = true, updatable = false)
  private User user;

  @Column(name = "employee_code", nullable = false, unique = true, length = 20, updatable = false)
  private String employeeCode;

  @Column(name = "full_name", nullable = false, length = 120)
  private String fullName;

  @Column(nullable = false, length = 10)
  private String mobile;

  @Column(name = "alt_mobile", length = 10)
  private String altMobile;

  @Column(length = 300)
  private String address;

  @Column(name = "joining_date", nullable = false)
  private LocalDate joiningDate;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 30)
  private EmployeeStatus status;

  @Column(length = 2000)
  private String notes;

  /** Object key of the photo in private storage (Q-26); null when there is none. */
  @Column(name = "photo_key", length = 200)
  private String photoKey;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  @Column(name = "created_by", updatable = false)
  private Long createdBy;

  @UpdateTimestamp
  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt;

  @Column(name = "updated_by")
  private Long updatedBy;

  @Version
  @Column(nullable = false)
  private long version;

  /** Contact and HR details (everything an admin can edit). */
  public record Details(
      String fullName,
      String mobile,
      String altMobile,
      String address,
      LocalDate joiningDate,
      String notes) {}

  public static Employee create(User user, String employeeCode, Details details, Long actorId) {
    Employee employee = new Employee();
    employee.publicId = UUID.randomUUID();
    employee.user = Objects.requireNonNull(user);
    employee.employeeCode = Objects.requireNonNull(employeeCode);
    employee.status = EmployeeStatus.ACTIVE;
    employee.createdBy = actorId;
    employee.apply(details, actorId);
    return employee;
  }

  public void update(Details details, Long actorId) {
    apply(details, actorId);
  }

  /** Only the employee's own name and mobile (from "My profile"). */
  public void updateContact(String fullName, String mobile, Long actorId) {
    this.fullName = Objects.requireNonNull(fullName);
    this.mobile = Objects.requireNonNull(mobile);
    this.updatedBy = actorId;
  }

  public void deactivate(Long actorId) {
    status = EmployeeStatus.INACTIVE;
    updatedBy = actorId;
  }

  public void activate(Long actorId) {
    status = EmployeeStatus.ACTIVE;
    updatedBy = actorId;
  }

  /** Sets or clears ({@code null}) the photo's storage key (Q-26). */
  public void changePhoto(String key, Long actorId) {
    this.photoKey = key;
    this.updatedBy = actorId;
  }

  public boolean isActive() {
    return status == EmployeeStatus.ACTIVE;
  }

  /** Audit snapshot (no secrets; mobile numbers are business data the admin already sees). */
  public Map<String, Object> snapshot() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("employeeCode", employeeCode);
    m.put("fullName", fullName);
    m.put("mobile", mobile);
    m.put("altMobile", altMobile);
    m.put("address", address);
    m.put("joiningDate", joiningDate == null ? null : joiningDate.toString());
    m.put("status", status == null ? null : status.name());
    m.put("notes", notes);
    return m;
  }

  private void apply(Details d, Long actorId) {
    this.fullName = Objects.requireNonNull(d.fullName());
    this.mobile = Objects.requireNonNull(d.mobile());
    this.altMobile = d.altMobile();
    this.address = d.address();
    this.joiningDate = Objects.requireNonNull(d.joiningDate());
    this.notes = d.notes();
    this.updatedBy = actorId;
  }
}
