package com.theroyal.customer.dto;

import com.theroyal.employee.dto.EmployeeBrief;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

/** Admin view of a customer (notes included; documents are a separate, permissioned call). */
public record CustomerResponse(
    UUID publicId,
    String customerRef,
    String fullName,
    String mobile,
    String altMobile,
    String address,
    String area,
    String city,
    LocalDate joiningDate,
    String notes,
    String status,
    boolean hasPhoto,
    String nomineeName,
    String nomineeMobile,
    boolean hasNomineeIdPhoto,
    EmployeeBrief collector,
    Instant createdAt,
    long version) {}
