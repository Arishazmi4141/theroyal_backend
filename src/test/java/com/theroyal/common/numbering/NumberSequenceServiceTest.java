package com.theroyal.common.numbering;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class NumberSequenceServiceTest {

  @Test
  void padsAndKeepsGrowingPastTheWidth() {
    assertThat(NumberSequenceService.format("TR-C-", 5, 42)).isEqualTo("TR-C-00042");
    assertThat(NumberSequenceService.format("TR-E-", 4, 1)).isEqualTo("TR-E-0001");
    assertThat(NumberSequenceService.format("TR-E-", 4, 12345)).isEqualTo("TR-E-12345");
  }
}
