package com.theroyal.employee.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record EmployeeResponse(
    UUID publicId,
    String employeeCode,
    String username,
    String fullName,
    String mobile,
    String altMobile,
    String address,
    LocalDate joiningDate,
    String status,
    String notes,
    boolean hasPhoto,
    long assignedCustomers,
    boolean mustChangePassword,
    Instant lastLoginAt,
    long version) {}
