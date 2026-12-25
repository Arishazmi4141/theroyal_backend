package com.theroyal.common.error;

import com.theroyal.common.api.ApiErrorResponse.FieldDetail;
import java.util.List;
import org.springframework.http.HttpStatus;

/** Field-level problems found by a service (HTTP 400 VALIDATION_FAILED, like bean validation). */
public class ValidationFailedException extends ApiException {

  private static final long serialVersionUID = 1L;

  private final transient List<FieldDetail> details;

  public ValidationFailedException(List<FieldDetail> details) {
    super(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Some fields need attention");
    this.details = List.copyOf(details);
  }

  public static ValidationFailedException of(String field, String message) {
    return new ValidationFailedException(List.of(new FieldDetail(field, message)));
  }

  public List<FieldDetail> details() {
    return details;
  }
}
