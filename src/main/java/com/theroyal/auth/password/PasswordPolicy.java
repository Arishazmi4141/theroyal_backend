package com.theroyal.auth.password;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * Password rules (CLAUDE.md §13, docs/08 §2.4): 8–64 characters, at least one letter and one digit,
 * must not contain the username, not a well-known password. BCrypt reads only the first 72 bytes,
 * so longer passwords are rejected instead of being silently truncated.
 */
@Component
public class PasswordPolicy {

  public static final int MIN_LENGTH = 8;
  public static final int MAX_LENGTH = 64;
  private static final int BCRYPT_MAX_BYTES = 72;

  /** Common passwords that pass the letter + digit rule. Compared case-insensitively. */
  private static final Set<String> COMMON =
      Set.of(
          "password1",
          "password12",
          "password123",
          "passw0rd",
          "p@ssw0rd",
          "abc12345",
          "abcd1234",
          "qwerty123",
          "qwerty12",
          "1q2w3e4r",
          "1qaz2wsx",
          "admin123",
          "admin1234",
          "welcome1",
          "welcome123",
          "letmein1",
          "iloveyou1",
          "india123",
          "test1234",
          "pass1234",
          "12345abc",
          "theroyal1",
          "theroyal123",
          "royal123",
          "changeme1");

  /**
   * @return the problems found, as user-facing messages (empty when the password is acceptable)
   */
  public List<String> check(String password, String username) {
    List<String> problems = new ArrayList<>();
    if (password == null || password.length() < MIN_LENGTH) {
      problems.add("must be at least " + MIN_LENGTH + " characters");
      return problems;
    }
    if (password.length() > MAX_LENGTH
        || password.getBytes(StandardCharsets.UTF_8).length > BCRYPT_MAX_BYTES) {
      problems.add("must be at most " + MAX_LENGTH + " characters");
      return problems;
    }
    if (password.chars().noneMatch(Character::isLetter)) {
      problems.add("must contain at least one letter");
    }
    if (password.chars().noneMatch(Character::isDigit)) {
      problems.add("must contain at least one digit");
    }
    if (!password.strip().equals(password)) {
      problems.add("must not start or end with a space");
    }
    String lower = password.toLowerCase(Locale.ROOT);
    if (username != null
        && !username.isBlank()
        && lower.contains(username.toLowerCase(Locale.ROOT))) {
      problems.add("must not contain the username");
    }
    if (COMMON.contains(lower)) {
      problems.add("is too common");
    }
    return problems;
  }
}
