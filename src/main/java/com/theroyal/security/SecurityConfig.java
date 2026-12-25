package com.theroyal.security;

import com.theroyal.config.AppProperties;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.method.configuration.EnableMethodSecurity;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

/**
 * Stateless, deny by default. Public: the health probes, sign-in and token refresh (and API docs
 * when explicitly enabled). Everything else needs a valid access token ({@link
 * JwtAuthenticationFilter}) and, per endpoint, a permission ({@code @PreAuthorize}). CSRF is off
 * because the API is called by the Next.js BFF with bearer tokens, never by a browser with cookies
 * (D-07); the BFF enforces SameSite cookies and an origin check.
 */
@Configuration(proxyBeanMethods = false)
@EnableMethodSecurity
public class SecurityConfig {

  private static final String[] PUBLIC_GET = {
    "/actuator/health", "/actuator/health/liveness", "/actuator/health/readiness"
  };

  /** Reachable without an access token; also skipped by {@link JwtAuthenticationFilter}. */
  static final String[] PUBLIC_POST = {
    "/api/v1/auth/login",
    "/api/v1/auth/refresh",
    "/api/v1/auth/reset-token/validate",
    "/api/v1/auth/reset-password"
  };

  private static final String[] API_DOCS = {
    "/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html"
  };

  @Bean
  SecurityFilterChain apiSecurity(
      HttpSecurity http,
      ErrorResponseWriter errors,
      JwtService jwtService,
      SessionValidator sessionValidator,
      org.springframework.core.env.Environment env)
      throws Exception {
    boolean docsEnabled = env.getProperty("springdoc.api-docs.enabled", Boolean.class, false);

    http.csrf(AbstractHttpConfigurer::disable)
        .cors(Customizer.withDefaults())
        .httpBasic(AbstractHttpConfigurer::disable)
        .formLogin(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .requestCache(AbstractHttpConfigurer::disable)
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .headers(h ->
            h.frameOptions(f -> f.deny())
                .contentSecurityPolicy(
                    csp -> csp.policyDirectives("default-src 'none'; frame-ancestors 'none'"))
                .referrerPolicy(r -> r.policy(ReferrerPolicy.NO_REFERRER))
                .httpStrictTransportSecurity(
                    hsts -> hsts.includeSubDomains(true).maxAgeInSeconds(31_536_000)))
        .exceptionHandling(e ->
            e.authenticationEntryPoint(errors.authenticationEntryPoint())
                .accessDeniedHandler(errors.accessDeniedHandler()))
        .authorizeHttpRequests(auth -> {
          auth.requestMatchers(HttpMethod.GET, PUBLIC_GET).permitAll();
          auth.requestMatchers(HttpMethod.POST, PUBLIC_POST).permitAll();
          if (docsEnabled) {
            auth.requestMatchers(HttpMethod.GET, API_DOCS).permitAll();
          }
          auth.anyRequest().authenticated();
        })
        .addFilterBefore(
            new JwtAuthenticationFilter(jwtService, sessionValidator, errors),
            UsernamePasswordAuthenticationFilter.class);
    return http.build();
  }

  /** Only the configured BFF origin(s); nothing when the list is empty. */
  @Bean
  CorsConfigurationSource corsConfigurationSource(AppProperties properties) {
    CorsConfiguration cors = new CorsConfiguration();
    cors.setAllowedOrigins(properties.cors().allowedOrigins());
    cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE"));
    cors.setAllowedHeaders(
        List.of("Authorization", "Content-Type", "Idempotency-Key", "X-Request-Id"));
    cors.setExposedHeaders(List.of("X-Request-Id"));
    cors.setAllowCredentials(false);
    cors.setMaxAge(600L);
    UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/api/**", cors);
    return source;
  }
}
