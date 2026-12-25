package com.theroyal.user.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

/** A role (ADMIN, EMPLOYEE, …). Its permissions live in {@code role_permissions} (seeded by V2). */
@Entity
@Table(name = "roles")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Role {

  public static final String ADMIN = "ADMIN";
  public static final String EMPLOYEE = "EMPLOYEE";

  @Id private Long id;

  @Column(nullable = false, unique = true, length = 30)
  private String code;

  @Column(nullable = false, length = 60)
  private String name;
}
