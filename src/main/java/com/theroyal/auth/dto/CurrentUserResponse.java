package com.theroyal.auth.dto;

import java.util.List;
import java.util.UUID;

/** The signed-in user as the frontend needs it (menus, redirects). Never internal ids. */
public record CurrentUserResponse(
    UUID publicId,
    String username,
    String fullName,
    String role,
    List<String> permissions,
    boolean mustChangePassword) {}
