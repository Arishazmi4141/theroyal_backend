package com.theroyal.assignment.dto;

import jakarta.validation.constraints.Size;
import java.util.UUID;

/** {@code employeeId} null ends the current assignment without a successor. */
public record AssignRequest(UUID employeeId, @Size(max = 200) String reason) {}
