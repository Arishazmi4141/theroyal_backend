package com.theroyal.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.theroyal.common.api.ApiErrorResponse;
import com.theroyal.common.api.ApiErrorResponse.ErrorBody;
import com.theroyal.common.web.RequestIdFilter;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.access.AccessDeniedHandler;
import org.springframework.stereotype.Component;

/** Writes 401/403 from the security filter chain in the same envelope as controller errors. */
@Component
public class ErrorResponseWriter {

  private final ObjectMapper objectMapper;

  public ErrorResponseWriter(ObjectMapper objectMapper) {
    this.objectMapper = objectMapper;
  }

  AuthenticationEntryPoint authenticationEntryPoint() {
    return (request, response, ex) ->
        write(response, HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Please sign in to continue");
  }

  AccessDeniedHandler accessDeniedHandler() {
    return (request, response, ex) ->
        write(response, HttpStatus.FORBIDDEN, "FORBIDDEN", "You do not have permission to do this");
  }

  /** Writes an error envelope directly (used by security filters, outside controllers). */
  public void write(HttpServletResponse response, HttpStatus status, String code, String message)
      throws IOException {
    response.setStatus(status.value());
    response.setContentType(MediaType.APPLICATION_JSON_VALUE);
    response.setCharacterEncoding("UTF-8");
    objectMapper.writeValue(
        response.getOutputStream(),
        ApiErrorResponse.of(new ErrorBody(code, message), RequestIdFilter.currentTraceId()));
  }
}
