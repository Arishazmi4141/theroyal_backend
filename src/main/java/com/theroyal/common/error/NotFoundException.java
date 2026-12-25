package com.theroyal.common.error;

import org.springframework.http.HttpStatus;

/**
 * The record does not exist <em>or is outside the caller's data scope</em> (D-10): both return the
 * same 404 so record existence is never leaked.
 */
public class NotFoundException extends ApiException {

  private static final long serialVersionUID = 1L;

  public NotFoundException(String resource) {
    super(HttpStatus.NOT_FOUND, "NOT_FOUND", resource + " not found");
  }
}
