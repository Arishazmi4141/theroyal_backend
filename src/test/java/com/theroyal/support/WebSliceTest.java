package com.theroyal.support;

import com.theroyal.common.error.AccessDeniedRecorder;
import com.theroyal.common.web.RequestIdFilter;
import com.theroyal.config.AppProperties;
import com.theroyal.config.JacksonConfig;
import com.theroyal.config.TimeConfig;
import com.theroyal.security.ErrorResponseWriter;
import com.theroyal.security.JwtService;
import com.theroyal.security.SecurityConfig;
import com.theroyal.security.SecurityProperties;
import com.theroyal.security.SessionValidator;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

/**
 * Base for {@code @WebMvcTest} slices: the real security chain, JSON settings, error handling and
 * token verification, without a database (session checks and audit are mocked).
 */
@Import({
  SecurityConfig.class,
  ErrorResponseWriter.class,
  JacksonConfig.class,
  RequestIdFilter.class,
  JwtService.class,
  TimeConfig.class
})
@EnableConfigurationProperties({AppProperties.class, SecurityProperties.class})
public abstract class WebSliceTest {

  @DynamicPropertySource
  static void secrets(DynamicPropertyRegistry registry) {
    registry.add("app.security.jwt.secret", TestSecrets::jwtSecret);
  }

  @MockitoBean protected SessionValidator sessionValidator;
  @MockitoBean protected AccessDeniedRecorder accessDeniedRecorder;
}
