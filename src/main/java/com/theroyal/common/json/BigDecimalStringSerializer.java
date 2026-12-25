package com.theroyal.common.json;

import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.databind.SerializerProvider;
import com.fasterxml.jackson.databind.ser.std.StdSerializer;
import java.io.IOException;
import java.math.BigDecimal;

/** Writes {@code 1234.50} as the JSON string {@code "1234.50"} (plain, never exponent form). */
public class BigDecimalStringSerializer extends StdSerializer<BigDecimal> {

  public BigDecimalStringSerializer() {
    super(BigDecimal.class);
  }

  @Override
  public void serialize(BigDecimal value, JsonGenerator gen, SerializerProvider provider)
      throws IOException {
    gen.writeString(value.toPlainString());
  }
}
