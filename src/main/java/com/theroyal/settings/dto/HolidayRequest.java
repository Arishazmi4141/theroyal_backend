package com.theroyal.settings.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

public record HolidayRequest(@NotNull LocalDate date, @NotBlank @Size(max = 80) String name) {}
