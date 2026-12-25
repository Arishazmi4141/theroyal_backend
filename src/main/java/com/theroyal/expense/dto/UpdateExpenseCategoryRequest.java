package com.theroyal.expense.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Renames a category; past expenses keep their category and account. */
public record UpdateExpenseCategoryRequest(
    @NotBlank @Size(max = 60) String name, @NotNull Long version) {}
