package com.theroyal.common.api;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.util.List;

/**
 * Error envelope (CLAUDE.md §12). Never contains stack traces, SQL, class names or secrets.
 *
 * <pre>{"success": false, "error": {"code": "…", "message": "…", "details": [...]}, "traceId": "…"}
 * </pre>
 */
public record ApiErrorResponse(boolean success, ErrorBody error, String traceId) {

  public static ApiErrorResponse of(ErrorBody error, String traceId) {
    return new ApiErrorResponse(false, error, traceId);
  }

  /** Machine-readable {@code code}, human-readable {@code message}, optional field details. */
  @JsonInclude(JsonInclude.Include.NON_EMPTY)
  public record ErrorBody(String code, String message, List<FieldDetail> details) {
    public ErrorBody(String code, String message) {
      this(code, message, List.of());
    }
  }

  /** One validation problem on one input field. */
  public record FieldDetail(String field, String message) {}
}
