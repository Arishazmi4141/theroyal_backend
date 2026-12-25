package com.theroyal.employee.dto;

/** The new employee plus the temporary password, returned this once and never again. */
public record EmployeeCreatedResponse(
    EmployeeResponse employee, String username, String temporaryPassword) {

  @Override
  public String toString() {
    return "EmployeeCreatedResponse[employee=" + employee.employeeCode() + ", password=***]";
  }
}
