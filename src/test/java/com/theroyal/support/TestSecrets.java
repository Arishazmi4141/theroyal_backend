package com.theroyal.support;

import java.security.SecureRandom;
import java.util.Base64;

/** Random per-run secrets for tests: nothing secret is ever written into the repository. */
public final class TestSecrets {

  private static final String JWT_SECRET = random(48);

  private TestSecrets() {}

  /** Stable within one JVM, so every test context shares it (and the Spring context cache). */
  public static String jwtSecret() {
    return JWT_SECRET;
  }

  public static String random(int bytes) {
    byte[] b = new byte[bytes];
    new SecureRandom().nextBytes(b);
    return Base64.getEncoder().encodeToString(b);
  }
}
