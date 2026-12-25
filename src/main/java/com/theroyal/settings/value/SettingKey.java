package com.theroyal.settings.value;

import java.util.Arrays;
import java.util.Optional;

/**
 * Every setting the application knows, with the type its JSON must match. A key that is not listed
 * here cannot be read or written through the API.
 */
public enum SettingKey {
  BUSINESS_PROFILE("business.profile", BusinessProfile.class),
  LOAN_DEFAULTS("loan.defaults", LoanDefaults.class),
  COLLECTION_POLICY("collection.policy", CollectionPolicy.class);

  private final String key;
  private final Class<?> type;

  SettingKey(String key, Class<?> type) {
    this.key = key;
    this.type = type;
  }

  public String key() {
    return key;
  }

  public Class<?> type() {
    return type;
  }

  public static Optional<SettingKey> fromKey(String key) {
    return Arrays.stream(values()).filter(k -> k.key.equals(key)).findFirst();
  }
}
