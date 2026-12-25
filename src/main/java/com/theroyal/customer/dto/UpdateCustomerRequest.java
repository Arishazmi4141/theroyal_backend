package com.theroyal.customer.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

/** Full replacement of the editable details; {@code version} from the last read (409 if stale). */
public record UpdateCustomerRequest(
    @NotNull Long version,
    @NotBlank @Size(max = 120) String fullName,
    @NotBlank @Size(max = 20) String mobile,
    @Size(max = 20) String altMobile,
    @NotBlank @Size(max = 300) String address,
    @Size(max = 60) String area,
    @NotBlank @Size(max = 60) String city,
    @NotNull LocalDate joiningDate,
    @Size(max = 2000) String notes,
    @Size(max = 120) String nomineeName,
    @Size(max = 20) String nomineeMobile) {}
