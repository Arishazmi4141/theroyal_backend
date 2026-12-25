package com.theroyal.common.text;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theroyal.common.error.ValidationFailedException;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class MobilesTest {

  @ParameterizedTest
  @ValueSource(
      strings = {
        "9876543210",
        "98765 43210",
        "+91 98765-43210",
        "+919876543210",
        "919876543210",
        "09876543210",
        "(98765) 43210"
      })
  void acceptsCommonWritings(String raw) {
    assertThat(Mobiles.normalize(raw, "mobile", true)).isEqualTo("9876543210");
  }

  @ParameterizedTest
  @ValueSource(strings = {"5876543210", "987654321", "98765432101", "abcdefghij", "+1 9876543210"})
  void rejectsNonIndianMobiles(String raw) {
    assertThatThrownBy(() -> Mobiles.normalize(raw, "mobile", true))
        .isInstanceOfSatisfying(
            ValidationFailedException.class,
            e -> assertThat(e.details().getFirst().field()).isEqualTo("mobile"));
  }

  @org.junit.jupiter.api.Test
  void blankIsNullUnlessRequiredAndMaskHidesTheMiddle() {
    assertThat(Mobiles.normalize("  ", "altMobile", false)).isNull();
    assertThatThrownBy(() -> Mobiles.normalize(null, "mobile", true))
        .isInstanceOf(ValidationFailedException.class);
    assertThat(Mobiles.mask("9876543210")).isEqualTo("98XXXXXX10");
  }
}
