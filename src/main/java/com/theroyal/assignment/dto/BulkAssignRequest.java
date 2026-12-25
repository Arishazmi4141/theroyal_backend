package com.theroyal.assignment.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;

public record BulkAssignRequest(
    @NotEmpty @Size(max = 200) List<@NotNull UUID> customerIds,
    @NotNull UUID employeeId,
    @Size(max = 200) String reason) {}
