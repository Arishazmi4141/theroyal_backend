package com.theroyal.user.entity;

/** Administrative state of a login. Temporary lock-out is {@code users.locked_until}. */
public enum UserStatus {
  ACTIVE,
  INACTIVE
}
