package com.theroyal.security;

import jakarta.servlet.http.HttpServletRequest;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Resolves the client IP and user agent. {@code X-Forwarded-For} is honoured only when {@code
 * app.security.trust-forwarded-for=true}, i.e. when the API is reachable only through the BFF or a
 * proxy that overwrites the header; otherwise a client could spoof its IP.
 */
@Component
public class ClientInfoResolver {

  private static final Pattern IP = Pattern.compile("[0-9A-Fa-f:.]{2,45}");
  private static final int MAX_USER_AGENT = 300;

  private final boolean trustForwardedFor;

  public ClientInfoResolver(SecurityProperties properties) {
    this.trustForwardedFor = properties.trustForwardedFor();
  }

  public ClientInfo resolve(HttpServletRequest request) {
    String ip = request.getRemoteAddr();
    if (trustForwardedFor) {
      String forwarded = request.getHeader("X-Forwarded-For");
      if (forwarded != null && !forwarded.isBlank()) {
        ip = forwarded.split(",", 2)[0].trim();
      }
    }
    if (ip == null || !IP.matcher(ip).matches()) {
      ip = null;
    }
    String userAgent = request.getHeader("User-Agent");
    if (userAgent != null) {
      userAgent = userAgent.replaceAll("\\p{Cntrl}", " ").strip();
      if (userAgent.length() > MAX_USER_AGENT) {
        userAgent = userAgent.substring(0, MAX_USER_AGENT);
      }
      if (userAgent.isEmpty()) {
        userAgent = null;
      }
    }
    return new ClientInfo(ip, userAgent);
  }
}
