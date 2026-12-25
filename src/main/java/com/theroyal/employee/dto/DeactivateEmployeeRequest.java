package com.theroyal.employee.dto;

import jakarta.validation.constraints.Size;
import java.util.UUID;

/**
 * @param reassignTo the active employee who takes over this employee's customers; required when
 *     they have any
 */
public record DeactivateEmployeeRequest(UUID reassignTo, @Size(max = 200) String reason) {}
