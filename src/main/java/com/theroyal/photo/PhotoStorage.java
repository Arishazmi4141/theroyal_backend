package com.theroyal.photo;

import com.theroyal.photo.dto.PhotoLink;

/** Private object storage for photos (Q-26). Keys never contain personal data. */
public interface PhotoStorage {

  /** False when no storage is configured; every other method then throws a 503. */
  boolean enabled();

  void put(String key, byte[] bytes, String contentType);

  void delete(String key);

  /** A signed, short-lived GET URL. */
  PhotoLink link(String key);
}
