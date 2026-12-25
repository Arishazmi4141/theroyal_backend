package com.theroyal.security;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Marks a controller method that is deliberately reachable without a permission check (sign-in,
 * token refresh). Every other controller method must carry {@code @PreAuthorize}; an architecture
 * test fails the build otherwise. The path must also be listed as public in {@link SecurityConfig}.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface PublicEndpoint {}
