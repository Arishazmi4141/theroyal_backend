package com.theroyal.profile;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** Own name and mobile (mobile is required for employees: collectors must be reachable). */
public record UpdateProfileRequest(
    @NotBlank @Size(max = 120) String fullName, @Size(max = 20) String mobile) {}
