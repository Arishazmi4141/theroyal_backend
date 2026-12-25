package com.theroyal.expense.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/** A new expense category (A-29 settings tab 5). */
public record ExpenseCategoryRequest(@NotBlank @Size(max = 60) String name) {}
