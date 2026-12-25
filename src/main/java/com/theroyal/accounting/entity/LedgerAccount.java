package com.theroyal.accounting.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** An account of the chart (seeded by V5). */
@Entity
@Table(name = "ledger_accounts")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class LedgerAccount {

  @Id
  @GeneratedValue(strategy = GenerationType.IDENTITY)
  private Long id;

  @Column(nullable = false, unique = true, length = 20, updatable = false)
  private String code;

  @Column(nullable = false, length = 80)
  private String name;

  @Column(nullable = false, length = 20, updatable = false)
  private String type;

  @Column(name = "parent_code", length = 20)
  private String parentCode;

  @Column(name = "is_header", nullable = false)
  private boolean header;

  @Column(name = "is_system", nullable = false)
  private boolean system;

  @Column(name = "employee_id")
  private Long employeeId;

  @Column(nullable = false, length = 30)
  private String status;

  @Column(name = "created_at", nullable = false, insertable = false, updatable = false)
  private Instant createdAt;

  public boolean isPostable() {
    return !header && "ACTIVE".equals(status);
  }
}
