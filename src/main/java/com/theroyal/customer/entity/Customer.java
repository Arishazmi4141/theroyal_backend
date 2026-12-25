package com.theroyal.customer.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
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

/** A borrower. Never deleted (financial history): status only. */
@Entity
@Table(name = "customers")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Customer {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(name = "public_id", nullable = false, unique = true, updatable = false)
  private UUID publicId;

  @Column(name = "customer_ref", nullable = false, unique = true, length = 20, updatable = false)
  private String customerRef;

  @Column(name = "full_name", nullable = false, length = 120)
  private String fullName;

  @Column(nullable = false, length = 10)
  private String mobile;

  @Column(name = "alt_mobile", length = 10)
  private String altMobile;

  @Column(nullable = false, length = 300)
  private String address;

  @Column(length = 60)
  private String area;

  @Column(nullable = false, length = 60)
  private String city;

  @Column(name = "joining_date", nullable = false)
  private LocalDate joiningDate;

  @Column(name = "photo_key", length = 200)
  private String photoKey;

  /** Optional nominee (owner request 2026-12-22). */
  @Column(name = "nominee_name", length = 120)
  private String nomineeName;

  @Column(name = "nominee_mobile", length = 10)
  private String nomineeMobile;

  /** Storage key of the nominee's Aadhaar photo; admins only (CUSTOMER_DOCUMENT_VIEW). */
  @Column(name = "nominee_id_photo_key", length = 200)
  private String nomineeIdPhotoKey;

  @Column(length = 2000)
  private String notes;

  @Enumerated(EnumType.STRING)
  @Column(nullable = false, length = 30)
  private CustomerStatus status;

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

  /** Everything an admin can edit. */
  public record Details(
      String fullName,
      String mobile,
      String altMobile,
      String address,
      String area,
      String city,
      LocalDate joiningDate,
      String notes,
      String nomineeName,
      String nomineeMobile) {}

  public static Customer create(String customerRef, Details details, Long actorId) {
    Customer customer = new Customer();
    customer.publicId = UUID.randomUUID();
    customer.customerRef = Objects.requireNonNull(customerRef);
    customer.status = CustomerStatus.ACTIVE;
    customer.createdBy = actorId;
    customer.apply(details, actorId);
    return customer;
  }

  public void update(Details details, Long actorId) {
    apply(details, actorId);
  }

  public void changeStatus(CustomerStatus newStatus, Long actorId) {
    status = Objects.requireNonNull(newStatus);
    updatedBy = actorId;
  }

  /** Sets or clears ({@code null}) the photo's storage key (Q-26). */
  public void changePhoto(String key, Long actorId) {
    this.photoKey = key;
    this.updatedBy = actorId;
  }

  /** Sets or clears ({@code null}) the storage key of the nominee's Aadhaar photo. */
  public void changeNomineeIdPhoto(String key, Long actorId) {
    this.nomineeIdPhotoKey = key;
    this.updatedBy = actorId;
  }

  public boolean isActive() {
    return status == CustomerStatus.ACTIVE;
  }

  public Map<String, Object> snapshot() {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("customerRef", customerRef);
    m.put("fullName", fullName);
    m.put("mobile", mobile);
    m.put("altMobile", altMobile);
    m.put("address", address);
    m.put("area", area);
    m.put("city", city);
    m.put("joiningDate", joiningDate == null ? null : joiningDate.toString());
    m.put("status", status == null ? null : status.name());
    m.put("notes", notes);
    m.put("nomineeName", nomineeName);
    m.put("nomineeMobile", nomineeMobile);
    return m;
  }

  private void apply(Details d, Long actorId) {
    this.fullName = Objects.requireNonNull(d.fullName());
    this.mobile = Objects.requireNonNull(d.mobile());
    this.altMobile = d.altMobile();
    this.address = Objects.requireNonNull(d.address());
    this.area = d.area();
    this.city = Objects.requireNonNull(d.city());
    this.joiningDate = Objects.requireNonNull(d.joiningDate());
    this.notes = d.notes();
    this.nomineeName = d.nomineeName();
    this.nomineeMobile = d.nomineeMobile();
    this.updatedBy = actorId;
  }
}
