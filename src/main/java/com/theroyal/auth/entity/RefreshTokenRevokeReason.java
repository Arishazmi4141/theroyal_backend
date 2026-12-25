package com.theroyal.auth.entity;

public enum RefreshTokenRevokeReason {
  ROTATED,
  LOGOUT,
  REUSE_DETECTED,
  PASSWORD_CHANGED,
  USER_DEACTIVATED,
  SIGN_OUT_ALL,
  PASSWORD_RESET
}
