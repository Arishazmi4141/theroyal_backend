package com.theroyal.common.json;

import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.databind.DeserializationContext;
import com.fasterxml.jackson.databind.deser.std.StdDeserializer;
import java.io.IOException;
import java.math.BigDecimal;
import java.util.regex.Pattern;

/**
 * Accepts decimals only as JSON strings in plain notation, e.g. {@code "1200.50"}.
 *
 * <p>JSON numbers are rejected so that no client can send a value that already went through binary
 * floating point. Precision per field (2 decimals for money, 4 for rates) is enforced with
 * {@code @Digits} on the DTO.
 */
public class StrictBigDecimalDeserializer extends StdDeserializer<BigDecimal> {

  /** Up to 12 integer digits (NUMERIC(14,2)) and up to 4 decimals (NUMERIC(9,4) rates). */
  private static final Pattern PLAIN_DECIMAL = Pattern.compile("-?\\d{1,12}(\\.\\d{1,4})?");

  public StrictBigDecimalDeserializer() {
    super(BigDecimal.class);
  }

  @Override
  public BigDecimal deserialize(JsonParser p, DeserializationContext ctxt) throws IOException {
    if (p.currentToken() != JsonToken.VALUE_STRING) {
      return (BigDecimal)
          ctxt.handleUnexpectedToken(
              BigDecimal.class,
              p.currentToken(),
              p,
              "Decimal values must be sent as strings, e.g. \"1200.50\"");
    }
    String text = p.getText().trim();
    if (!PLAIN_DECIMAL.matcher(text).matches()) {
      return (BigDecimal)
          ctxt.handleWeirdStringValue(
              BigDecimal.class, text, "not a plain decimal with up to 4 decimal places");
    }
    return new BigDecimal(text);
  }
}
