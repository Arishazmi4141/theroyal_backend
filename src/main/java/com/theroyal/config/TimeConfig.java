package com.theroyal.config;

import java.time.Clock;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * The single source of "now". Everything that needs today's date injects this {@link Clock}, so
 * tests can fix time and the business date is always computed in Asia/Kolkata.
 */
@Configuration(proxyBeanMethods = false)
public class TimeConfig {

  @Bean
  Clock businessClock(AppProperties properties) {
    return Clock.system(properties.businessZone());
  }
}
