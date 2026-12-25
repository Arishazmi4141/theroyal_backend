package com.theroyal.customer.dto;

import com.theroyal.employee.dto.EmployeeBrief;
import java.time.LocalDate;
import java.util.UUID;

public record CustomerListItem(
    UUID publicId,
    String customerRef,
    String fullName,
    String mobile,
    String area,
    String city,
    String status,
    LocalDate joiningDate,
    boolean hasPhoto,
    EmployeeBrief collector) {}
