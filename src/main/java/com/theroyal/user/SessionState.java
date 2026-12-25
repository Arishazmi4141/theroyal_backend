package com.theroyal.user;

import com.theroyal.user.entity.UserStatus;

/** What the token filter needs to know about a user on every request. */
public record SessionState(long userId, UserStatus status, int tokenVersion) {}
