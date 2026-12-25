package com.theroyal.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.theroyal.auth.password.PasswordPolicy;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class PasswordPolicyTest {

  final PasswordPolicy policy = new PasswordPolicy();

  @Test
  void acceptsAReasonablePassword() {
    assertThat(policy.check("Garden-Lamp-42", "ravi")).isEmpty();
  }

  @ParameterizedTest
  @CsvSource(
      delimiter = '|',
      value = {
        "abc12        | must be at least 8 characters",
        "abcdefghij   | must contain at least one digit",
        "1234567890   | must contain at least one letter",
        "ravi-2026x   | must not contain the username",
        "RAVI-2026x   | must not contain the username",
        "Password1    | is too common",
      })
  void rejects(String password, String problem) {
    assertThat(policy.check(password, "ravi")).contains(problem);
  }

  @Test
  void rejectsLeadingOrTrailingSpaces() {
    assertThat(policy.check(" Garden-Lamp-42", "ravi"))
        .contains("must not start or end with a space");
  }

  @Test
  void rejectsWhatBcryptWouldTruncate() {
    assertThat(policy.check("a1".repeat(33), "ravi")).contains("must be at most 64 characters");
    // 30 characters but 90 bytes in UTF-8: BCrypt would only see the first 72 bytes.
    assertThat(policy.check("अ".repeat(29) + "1", "ravi"))
        .contains("must be at most 64 characters");
  }

  @Test
  void nullIsRejectedNotThrown() {
    assertThat(policy.check(null, "ravi")).isNotEmpty();
  }
}
