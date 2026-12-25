package com.theroyal.common.money;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RupeesTest {

  @ParameterizedTest
  @CsvSource({
    "0, ₹0.00",
    "5, ₹5.00",
    "200.5, ₹200.50",
    "999.99, ₹999.99",
    "1000, '₹1,000.00'",
    "24000, '₹24,000.00'",
    "123456, '₹1,23,456.00'",
    "1234567.8, '₹12,34,567.80'",
    "12345678.90, '₹1,23,45,678.90'",
    "-1500, '-₹1,500.00'"
  })
  void indianGrouping(String amount, String expected) {
    assertThat(Rupees.format(new BigDecimal(amount))).isEqualTo(expected);
  }
}
