package com.theroyal.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Optional;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates {@code Authorization: Bearer <access token>}:
 *
 * <ol>
 *   <li>signature, issuer and expiry ({@link JwtService});
 *   <li>user still active and token version unchanged ({@link SessionValidator});
 *   <li>while a password change is required, only change-password, me and logout pass.
 * </ol>
 *
 * Without a header the request continues unauthenticated and protected paths answer 401. Not a
 * Spring bean on purpose: it is registered only inside the security filter chain.
 */
public class JwtAuthenticationFilter extends OncePerRequestFilter {

  static final Set<String> ALLOWED_WHILE_PASSWORD_CHANGE_REQUIRED =
      Set.of("/api/v1/auth/change-password", "/api/v1/auth/me", "/api/v1/auth/logout");

  private static final String BEARER = "Bearer ";

  private final JwtService jwtService;
  private final SessionValidator sessionValidator;
  private final ErrorResponseWriter errors;

  public JwtAuthenticationFilter(
      JwtService jwtService, SessionValidator sessionValidator, ErrorResponseWriter errors) {
    this.jwtService = jwtService;
    this.sessionValidator = sessionValidator;
    this.errors = errors;
  }

  private static final Set<String> PUBLIC_POST = Set.of(SecurityConfig.PUBLIC_POST);

  /** Sign-in, refresh and reset never use an access token; a stale one must not block them. */
  @Override
  protected boolean shouldNotFilter(HttpServletRequest request) {
    return "POST".equals(request.getMethod()) && PUBLIC_POST.contains(pathWithinApp(request));
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {
    String header = request.getHeader("Authorization");
    if (header == null || !header.regionMatches(true, 0, BEARER, 0, BEARER.length())) {
      chain.doFilter(request, response);
      return;
    }

    AccessTokenClaims claims;
    try {
      claims = jwtService.verify(header.substring(BEARER.length()).strip());
    } catch (InvalidTokenException e) {
      SecurityContextHolder.clearContext();
      if (e.expired()) {
        errors.write(
            response, HttpStatus.UNAUTHORIZED, "TOKEN_EXPIRED", "Your session has expired");
      } else {
        errors.write(
            response, HttpStatus.UNAUTHORIZED, "UNAUTHENTICATED", "Please sign in to continue");
      }
      return;
    }

    Optional<Long> userId = sessionValidator.validate(claims);
    if (userId.isEmpty()) {
      SecurityContextHolder.clearContext();
      errors.write(
          response, HttpStatus.UNAUTHORIZED, "SESSION_ENDED", "Please sign in again to continue");
      return;
    }

    if (claims.passwordChangeRequired()
        && !ALLOWED_WHILE_PASSWORD_CHANGE_REQUIRED.contains(pathWithinApp(request))) {
      errors.write(
          response,
          HttpStatus.FORBIDDEN,
          "PASSWORD_CHANGE_REQUIRED",
          "Please change your password to continue");
      return;
    }

    AuthenticatedUser principal =
        new AuthenticatedUser(
            userId.get(),
            claims.subject(),
            claims.role(),
            claims.permissions(),
            claims.passwordChangeRequired());
    UsernamePasswordAuthenticationToken authentication =
        UsernamePasswordAuthenticationToken.authenticated(
            principal,
            null,
            claims.permissions().stream().map(SimpleGrantedAuthority::new).toList());
    SecurityContext context = SecurityContextHolder.createEmptyContext();
    context.setAuthentication(authentication);
    SecurityContextHolder.setContext(context);
    try {
      chain.doFilter(request, response);
    } finally {
      SecurityContextHolder.clearContext();
    }
  }

  private static String pathWithinApp(HttpServletRequest request) {
    String uri = request.getRequestURI();
    String context = request.getContextPath();
    return context != null && !context.isEmpty() && uri.startsWith(context)
        ? uri.substring(context.length())
        : uri;
  }
}
