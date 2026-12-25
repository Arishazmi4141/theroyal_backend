package com.theroyal.employee.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

public record EmployeeListItem(
    UUID publicId,
    String employeeCode,
    String fullName,
    String mobile,
    String username,
    String status,
    LocalDate joiningDate,
    boolean hasPhoto,
    long assignedCustomers,
    Instant lastLoginAt) {}
