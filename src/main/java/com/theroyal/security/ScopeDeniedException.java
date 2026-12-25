package com.theroyal.security;

import com.theroyal.common.error.NotFoundException;

/**
 * The record exists but is outside the caller's data scope. Answered exactly like a missing record
 * (404, D-10); transactions do not roll back on it so the ACCESS_DENIED_SCOPE audit row is kept.
 */
public class ScopeDeniedException extends NotFoundException {

  private static final long serialVersionUID = 1L;

  public ScopeDeniedException(String resource) {
    super(resource);
  }
}
