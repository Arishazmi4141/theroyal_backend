package com.theroyal.customer.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.UUID;

/**
 * {@code joiningDate} defaults to today (IST); {@code collectorId} (an active employee), {@code
 * document} and the nominee's name and mobile are optional (the nominee's Aadhaar photo is a
 * separate upload).
 */
public record CreateCustomerRequest(
    @NotBlank @Size(max = 120) String fullName,
    @NotBlank @Size(max = 20) String mobile,
    @Size(max = 20) String altMobile,
    @NotBlank @Size(max = 300) String address,
    @Size(max = 60) String area,
    @NotBlank @Size(max = 60) String city,
    LocalDate joiningDate,
    @Size(max = 2000) String notes,
    UUID collectorId,
    @Valid DocumentRequest document,
    @Size(max = 120) String nomineeName,
    @Size(max = 20) String nomineeMobile) {}
