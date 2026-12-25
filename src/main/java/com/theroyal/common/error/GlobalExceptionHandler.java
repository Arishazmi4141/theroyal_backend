package com.theroyal.common.error;

import com.fasterxml.jackson.databind.JsonMappingException;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import com.fasterxml.jackson.databind.exc.UnrecognizedPropertyException;
import com.theroyal.common.api.ApiErrorResponse;
import com.theroyal.common.api.ApiErrorResponse.ErrorBody;
import com.theroyal.common.api.ApiErrorResponse.FieldDetail;
import com.theroyal.common.web.RequestIdFilter;
import com.theroyal.security.RateLimitedException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.ConstraintViolationException;
import java.math.BigDecimal;
import java.util.List;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.orm.ObjectOptimisticLockingFailureException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.HttpMediaTypeNotSupportedException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.multipart.support.MissingServletRequestPartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * Maps every exception to the error envelope. Clients get a stable code, a safe message and the
 * trace id; details of unexpected failures go to the server log only.
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

  private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

  private final AccessDeniedRecorder accessDeniedRecorder;

  public GlobalExceptionHandler(AccessDeniedRecorder accessDeniedRecorder) {
    this.accessDeniedRecorder = accessDeniedRecorder;
  }

  @ExceptionHandler(ApiException.class)
  ResponseEntity<ApiErrorResponse> handleApi(ApiException ex) {
    if (ex instanceof ValidationFailedException vfe) {
      return validationFailed(vfe.details());
    }
    ResponseEntity<ApiErrorResponse> response =
        respond(ex.status(), new ErrorBody(ex.code(), ex.getMessage()));
    if (ex instanceof RateLimitedException rle) {
      return ResponseEntity.status(response.getStatusCode())
          .header(HttpHeaders.RETRY_AFTER, Long.toString(rle.retryAfterSeconds()))
          .body(response.getBody());
    }
    return response;
  }

  @ExceptionHandler(MethodArgumentNotValidException.class)
  ResponseEntity<ApiErrorResponse> handleBodyValidation(MethodArgumentNotValidException ex) {
    List<FieldDetail> details =
        ex.getBindingResult().getFieldErrors().stream()
            .map(fe -> new FieldDetail(fe.getField(), fe.getDefaultMessage()))
            .collect(Collectors.toList());
    ex.getBindingResult()
        .getGlobalErrors()
        .forEach(ge -> details.add(new FieldDetail(ge.getObjectName(), ge.getDefaultMessage())));
    return validationFailed(details);
  }

  @ExceptionHandler(HandlerMethodValidationException.class)
  ResponseEntity<ApiErrorResponse> handleParamValidation(HandlerMethodValidationException ex) {
    List<FieldDetail> details =
        ex.getParameterValidationResults().stream()
            .flatMap(r ->
                r.getResolvableErrors().stream()
                    .map(e ->
                        new FieldDetail(
                            r.getMethodParameter().getParameterName(), e.getDefaultMessage())))
            .toList();
    return validationFailed(details);
  }

  @ExceptionHandler(ConstraintViolationException.class)
  ResponseEntity<ApiErrorResponse> handleConstraint(ConstraintViolationException ex) {
    List<FieldDetail> details =
        ex.getConstraintViolations().stream()
            .map(v -> new FieldDetail(lastNode(v.getPropertyPath().toString()), v.getMessage()))
            .toList();
    return validationFailed(details);
  }

  @ExceptionHandler(HttpMessageNotReadableException.class)
  ResponseEntity<ApiErrorResponse> handleUnreadable(HttpMessageNotReadableException ex) {
    if (ex.getCause() instanceof JsonMappingException jme && !jme.getPath().isEmpty()) {
      String field = fieldPath(jme);
      String message;
      if (jme instanceof UnrecognizedPropertyException) {
        message = "is not a recognised field";
      } else if (BigDecimal.class.equals(targetType(jme))) {
        message = "must be a decimal string, e.g. \"1200.50\"";
      } else {
        message = "has an invalid value";
      }
      return validationFailed(List.of(new FieldDetail(field, message)));
    }
    return respond(
        HttpStatus.BAD_REQUEST, new ErrorBody("MALFORMED_REQUEST", "The request body is invalid"));
  }

  @ExceptionHandler(MethodArgumentTypeMismatchException.class)
  ResponseEntity<ApiErrorResponse> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
    return validationFailed(List.of(new FieldDetail(ex.getName(), "has an invalid value")));
  }

  @ExceptionHandler(MissingServletRequestParameterException.class)
  ResponseEntity<ApiErrorResponse> handleMissingParam(MissingServletRequestParameterException ex) {
    return validationFailed(List.of(new FieldDetail(ex.getParameterName(), "is required")));
  }

  @ExceptionHandler(MissingRequestHeaderException.class)
  ResponseEntity<ApiErrorResponse> handleMissingHeader(MissingRequestHeaderException ex) {
    return respond(
        HttpStatus.BAD_REQUEST,
        new ErrorBody("MISSING_HEADER", "Required header " + ex.getHeaderName() + " is missing"));
  }

  @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
  ResponseEntity<ApiErrorResponse> handleMethod(HttpRequestMethodNotSupportedException ex) {
    return respond(
        HttpStatus.METHOD_NOT_ALLOWED,
        new ErrorBody("METHOD_NOT_ALLOWED", "This method is not allowed here"));
  }

  @ExceptionHandler(HttpMediaTypeNotSupportedException.class)
  ResponseEntity<ApiErrorResponse> handleMediaType(HttpMediaTypeNotSupportedException ex) {
    return respond(
        HttpStatus.UNSUPPORTED_MEDIA_TYPE,
        new ErrorBody("UNSUPPORTED_MEDIA_TYPE", "Send the request body as application/json"));
  }

  @ExceptionHandler(MaxUploadSizeExceededException.class)
  ResponseEntity<ApiErrorResponse> handleTooLarge(MaxUploadSizeExceededException ex) {
    return respond(
        HttpStatus.PAYLOAD_TOO_LARGE,
        new ErrorBody("FILE_TOO_LARGE", "The file is larger than allowed (5 MB)"));
  }

  @ExceptionHandler(MissingServletRequestPartException.class)
  ResponseEntity<ApiErrorResponse> handleMissingPart(MissingServletRequestPartException ex) {
    return validationFailed(List.of(new FieldDetail(ex.getRequestPartName(), "is required")));
  }

  @ExceptionHandler(MultipartException.class)
  ResponseEntity<ApiErrorResponse> handleMultipart(MultipartException ex) {
    return respond(
        HttpStatus.BAD_REQUEST,
        new ErrorBody("MALFORMED_REQUEST", "The uploaded form data is invalid"));
  }

  @ExceptionHandler(NoResourceFoundException.class)
  ResponseEntity<ApiErrorResponse> handleNoResource(NoResourceFoundException ex) {
    return respond(HttpStatus.NOT_FOUND, new ErrorBody("NOT_FOUND", "Not found"));
  }

  @ExceptionHandler(AuthenticationException.class)
  ResponseEntity<ApiErrorResponse> handleAuthentication(AuthenticationException ex) {
    return respond(
        HttpStatus.UNAUTHORIZED, new ErrorBody("UNAUTHENTICATED", "Please sign in to continue"));
  }

  @ExceptionHandler(AccessDeniedException.class)
  ResponseEntity<ApiErrorResponse> handleAccessDenied(
      AccessDeniedException ex, HttpServletRequest request) {
    accessDeniedRecorder.record(request);
    return respond(
        HttpStatus.FORBIDDEN, new ErrorBody("FORBIDDEN", "You do not have permission to do this"));
  }

  @ExceptionHandler(ObjectOptimisticLockingFailureException.class)
  ResponseEntity<ApiErrorResponse> handleOptimisticLock(
      ObjectOptimisticLockingFailureException ex) {
    return respond(
        HttpStatus.CONFLICT,
        new ErrorBody(
            "VERSION_CONFLICT", "This record was changed by someone else. Reload and try again."));
  }

  @ExceptionHandler(DataIntegrityViolationException.class)
  ResponseEntity<ApiErrorResponse> handleIntegrity(DataIntegrityViolationException ex) {
    log.warn("Data integrity violation: {}", ex.getMostSpecificCause().getClass().getSimpleName());
    return respond(
        HttpStatus.CONFLICT,
        new ErrorBody("DATA_CONFLICT", "The change conflicts with existing data"));
  }

  @ExceptionHandler(Exception.class)
  ResponseEntity<ApiErrorResponse> handleUnexpected(Exception ex) {
    log.error("Unhandled exception", ex);
    return respond(
        HttpStatus.INTERNAL_SERVER_ERROR,
        new ErrorBody(
            "INTERNAL_ERROR", "Something went wrong. Your data is safe. Please try again."));
  }

  private static ResponseEntity<ApiErrorResponse> validationFailed(List<FieldDetail> details) {
    return respond(
        HttpStatus.BAD_REQUEST,
        new ErrorBody("VALIDATION_FAILED", "Some fields need attention", details));
  }

  private static ResponseEntity<ApiErrorResponse> respond(HttpStatus status, ErrorBody body) {
    return ResponseEntity.status(status)
        .body(ApiErrorResponse.of(body, RequestIdFilter.currentTraceId()));
  }

  private static String fieldPath(JsonMappingException ex) {
    StringBuilder sb = new StringBuilder();
    for (JsonMappingException.Reference ref : ex.getPath()) {
      if (ref.getFieldName() != null) {
        if (!sb.isEmpty()) {
          sb.append('.');
        }
        sb.append(ref.getFieldName());
      } else if (ref.getIndex() >= 0) {
        sb.append('[').append(ref.getIndex()).append(']');
      }
    }
    return sb.toString();
  }

  private static Class<?> targetType(JsonMappingException ex) {
    if (ex instanceof InvalidFormatException ife) {
      return ife.getTargetType();
    }
    if (ex instanceof com.fasterxml.jackson.databind.exc.MismatchedInputException mie) {
      return mie.getTargetType();
    }
    return null;
  }

  private static String lastNode(String path) {
    int dot = path.lastIndexOf('.');
    return dot < 0 ? path : path.substring(dot + 1);
  }
}
