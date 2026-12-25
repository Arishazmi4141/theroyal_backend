package com.theroyal.employee.dto;

import com.theroyal.employee.entity.Employee;
import java.util.UUID;

/** How an employee appears inside other resources (e.g. a customer's collector). */
public record EmployeeBrief(UUID publicId, String employeeCode, String fullName) {

  public static EmployeeBrief of(Employee e) {
    return e == null
        ? null
        : new EmployeeBrief(e.getPublicId(), e.getEmployeeCode(), e.getFullName());
  }
}
