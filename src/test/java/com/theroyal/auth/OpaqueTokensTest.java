package com.theroyal.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.theroyal.auth.service.OpaqueTokens;
import org.junit.jupiter.api.Test;

class OpaqueTokensTest {

  @Test
  void tokensAre256BitBase64Url() {
    String token = OpaqueTokens.generate();
    assertThat(token).hasSize(43).matches("[A-Za-z0-9_-]+");
    assertThat(OpaqueTokens.looksValid(token)).isTrue();
    assertThat(OpaqueTokens.generate()).isNotEqualTo(token);
  }

  @Test
  void hashIsStableLowerHexSha256() {
    // SHA-256("abc"), FIPS 180-2 test vector.
    assertThat(OpaqueTokens.hash("abc"))
        .isEqualTo("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad");
  }

  @Test
  void malformedTokensAreRejectedEarly() {
    assertThat(OpaqueTokens.looksValid(null)).isFalse();
    assertThat(OpaqueTokens.looksValid("short")).isFalse();
    assertThat(OpaqueTokens.looksValid("a".repeat(42) + "=")).isFalse();
  }
}
