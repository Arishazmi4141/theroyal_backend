package com.theroyal.employee.dto;

/** {@code username} is the normalised (lower-case) form that would be stored. */
public record UsernameAvailability(String username, boolean available) {}
