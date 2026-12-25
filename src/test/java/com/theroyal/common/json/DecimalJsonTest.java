package com.theroyal.common.json;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.exc.InvalidFormatException;
import com.fasterxml.jackson.databind.exc.MismatchedInputException;
import com.theroyal.config.JacksonConfig;
import java.math.BigDecimal;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class DecimalJsonTest {

  record Amount(BigDecimal amount) {}

  private final ObjectMapper mapper =
      new ObjectMapper().registerModule(JacksonConfig.decimalModule());

  @Test
  void serialisesAsPlainString() throws Exception {
    assertThat(mapper.writeValueAsString(new Amount(new BigDecimal("1234.50"))))
        .isEqualTo("{\"amount\":\"1234.50\"}");
    assertThat(mapper.writeValueAsString(new Amount(new BigDecimal("1E+3"))))
        .isEqualTo("{\"amount\":\"1000\"}");
  }

  @ParameterizedTest
  @ValueSource(strings = {"0", "0.01", "1200.50", "-500.00", "999999999999.99", "12.5000"})
  void acceptsPlainDecimalStrings(String value) throws Exception {
    Amount a = mapper.readValue("{\"amount\":\"" + value + "\"}", Amount.class);
    assertThat(a.amount()).isEqualByComparingTo(value);
    assertThat(a.amount().toPlainString()).isEqualTo(value);
  }

  @ParameterizedTest
  @ValueSource(strings = {"1e3", "1,200", "12.34567", "", " ", "abc", "1234567890123", "+5"})
  void rejectsMalformedStrings(String value) {
    assertThatThrownBy(() -> mapper.readValue("{\"amount\":\"" + value + "\"}", Amount.class))
        .isInstanceOf(InvalidFormatException.class);
  }

  @ParameterizedTest
  @ValueSource(strings = {"1200.5", "1200", "0.1", "true"})
  void rejectsJsonNumbersAndOtherTokens(String raw) {
    assertThatThrownBy(() -> mapper.readValue("{\"amount\":" + raw + "}", Amount.class))
        .isInstanceOf(MismatchedInputException.class)
        .hasMessageContaining("must be sent as strings");
  }
}
