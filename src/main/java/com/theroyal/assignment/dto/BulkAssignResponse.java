package com.theroyal.assignment.dto;

/** {@code unchanged} = customers already assigned to that employee. */
public record BulkAssignResponse(int changed, int unchanged) {}
