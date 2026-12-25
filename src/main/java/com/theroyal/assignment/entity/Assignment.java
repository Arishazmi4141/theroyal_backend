package com.theroyal.assignment.entity;

import com.theroyal.customer.entity.Customer;
import com.theroyal.employee.entity.Employee;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import java.time.Instant;
import java.time.LocalDate;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;

/**
 * Which employee collects from which customer, and since when. {@code validTo == null} means
 * current; ended rows are history and are never deleted.
 */
@Entity
@Table(name = "employee_customer_assignments")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Assignment {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "employee_id", nullable = false, updatable = false)
  private Employee employee;

  @ManyToOne(fetch = FetchType.LAZY, optional = false)
  @JoinColumn(name = "customer_id", nullable = false, updatable = false)
  private Customer customer;

  @Column(name = "valid_from", nullable = false, updatable = false)
  private LocalDate validFrom;

  @Column(name = "valid_to")
  private LocalDate validTo;

  @Column(name = "assigned_by", updatable = false)
  private Long assignedBy;

  @Column(length = 200, updatable = false)
  private String reason;

  @Column(name = "ended_by")
  private Long endedBy;

  @Column(name = "end_reason", length = 200)
  private String endReason;

  @CreationTimestamp
  @Column(name = "created_at", nullable = false, updatable = false)
  private Instant createdAt;

  public Assignment(
      Employee employee, Customer customer, LocalDate validFrom, Long assignedBy, String reason) {
    this.employee = employee;
    this.customer = customer;
    this.validFrom = validFrom;
    this.assignedBy = assignedBy;
    this.reason = reason;
  }

  public boolean isCurrent() {
    return validTo == null;
  }

  public void end(LocalDate on, Long actorId, String why) {
    if (validTo == null) {
      validTo = on;
      endedBy = actorId;
      endReason = why;
    }
  }
}
