package com.theroyal.customer.dto;

import com.theroyal.customer.entity.DocumentType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/**
 * Only the last 4 characters of the ID number are accepted (and stored): a full Aadhaar number
 * cannot reach the database.
 */
public record DocumentRequest(
    @NotNull DocumentType docType,
    @NotBlank
        @Pattern(
            regexp = "[A-Za-z0-9]{4}",
            message = "must be exactly the last 4 letters or digits")
        String lastFour) {}
