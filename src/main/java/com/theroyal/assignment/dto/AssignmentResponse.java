package com.theroyal.assignment.dto;

import com.theroyal.assignment.entity.Assignment;
import com.theroyal.customer.dto.CustomerBrief;
import com.theroyal.employee.dto.EmployeeBrief;
import java.time.LocalDate;

/** One assignment period (current when {@code validTo} is null). */
public record AssignmentResponse(
    CustomerBrief customer,
    EmployeeBrief employee,
    LocalDate validFrom,
    LocalDate validTo,
    String reason,
    String endReason) {

  public static AssignmentResponse of(Assignment a) {
    return new AssignmentResponse(
        CustomerBrief.of(a.getCustomer()),
        EmployeeBrief.of(a.getEmployee()),
        a.getValidFrom(),
        a.getValidTo(),
        a.getReason(),
        a.getEndReason());
  }
}
