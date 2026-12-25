package com.theroyal.config;

import com.fasterxml.jackson.databind.Module;
import com.fasterxml.jackson.databind.module.SimpleModule;
import com.theroyal.common.json.BigDecimalStringSerializer;
import com.theroyal.common.json.StrictBigDecimalDeserializer;
import java.math.BigDecimal;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** JSON rules: every {@link BigDecimal} (money, rates) travels as a string (CLAUDE.md §0.8). */
@Configuration(proxyBeanMethods = false)
public class JacksonConfig {

  @Bean
  Module decimalAsStringModule() {
    return decimalModule();
  }

  /** Exposed for tests and non-Spring mappers. */
  public static SimpleModule decimalModule() {
    SimpleModule module = new SimpleModule("royal-decimals");
    module.addSerializer(BigDecimal.class, new BigDecimalStringSerializer());
    module.addDeserializer(BigDecimal.class, new StrictBigDecimalDeserializer());
    return module;
  }
}
