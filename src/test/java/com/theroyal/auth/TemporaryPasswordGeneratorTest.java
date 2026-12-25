package com.theroyal.auth;

import static org.assertj.core.api.Assertions.assertThat;

import com.theroyal.auth.password.PasswordPolicy;
import com.theroyal.auth.password.TemporaryPasswordGenerator;
import java.util.HashSet;
import java.util.Set;
import org.junit.jupiter.api.Test;

class TemporaryPasswordGeneratorTest {

  @Test
  void passwordsAreUniqueReadableAndAcceptedByThePolicy() {
    TemporaryPasswordGenerator generator = new TemporaryPasswordGenerator();
    PasswordPolicy policy = new PasswordPolicy();
    Set<String> seen = new HashSet<>();
    for (int i = 0; i < 2_000; i++) {
      String password = generator.generate();
      assertThat(password).hasSize(12).doesNotContainPattern("[0O1lI]");
      assertThat(policy.check(password, "ravi")).isEmpty();
      assertThat(seen.add(password)).isTrue();
    }
  }
}
