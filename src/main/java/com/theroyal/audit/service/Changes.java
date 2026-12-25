package com.theroyal.audit.service;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** Before/after maps reduced to the fields that changed (for UPDATE audit entries). */
public record Changes(Map<String, Object> before, Map<String, Object> after) {

  public static Changes between(Map<String, Object> before, Map<String, Object> after) {
    Map<String, Object> b = new LinkedHashMap<>();
    Map<String, Object> a = new LinkedHashMap<>();
    for (String key : after.keySet()) {
      Object oldValue = before.get(key);
      Object newValue = after.get(key);
      if (!Objects.equals(oldValue, newValue)) {
        b.put(key, oldValue);
        a.put(key, newValue);
      }
    }
    return new Changes(b, a);
  }

  public boolean isEmpty() {
    return after.isEmpty();
  }
}
