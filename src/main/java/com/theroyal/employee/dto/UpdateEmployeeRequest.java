package com.theroyal.employee.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

/** Full replacement of the editable details; {@code version} from the last read (409 if stale). */
public record UpdateEmployeeRequest(
    @NotNull Long version,
    @NotBlank @Size(max = 120) String fullName,
    @NotBlank @Size(max = 20) String mobile,
    @Size(max = 20) String altMobile,
    @Size(max = 300) String address,
    @NotNull LocalDate joiningDate,
    @Size(max = 2000) String notes) {}
