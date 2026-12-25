package com.theroyal.employee.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

/** {@code joiningDate} defaults to today (IST). The login gets a temporary password. */
public record CreateEmployeeRequest(
    @NotBlank @Size(max = 120) String fullName,
    @NotBlank @Size(max = 20) String mobile,
    @Size(max = 20) String altMobile,
    @Size(max = 300) String address,
    LocalDate joiningDate,
    @NotBlank @Size(max = 40) String username,
    @Size(max = 2000) String notes) {}
