package com.theroyal.common.text;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TextsTest {

  @Test
  void cleansAndEscapes() {
    assertThat(Texts.clean("  Ravi \n  Kumar ")).isEqualTo("Ravi Kumar");
    assertThat(Texts.clean("   ")).isNull();
    assertThat(Texts.cleanMultiline(" line 1\r\nline 2 ")).isEqualTo("line 1\nline 2");
    assertThat(Texts.likeContains("50%_a\\b")).isEqualTo("%50\\%\\_a\\\\b%");
  }
}
