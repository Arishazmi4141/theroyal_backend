package com.theroyal.photo;

import com.theroyal.photo.dto.PhotoLink;

/** Used when no Cloudinary settings are given: photos are unavailable, nothing else is affected. */
final class DisabledPhotoStorage implements PhotoStorage {

  @Override
  public boolean enabled() {
    return false;
  }

  @Override
  public void put(String key, byte[] bytes, String contentType) {
    throw PhotoStorageUnavailableException.notConfigured();
  }

  @Override
  public void delete(String key) {
    throw PhotoStorageUnavailableException.notConfigured();
  }

  @Override
  public PhotoLink link(String key) {
    throw PhotoStorageUnavailableException.notConfigured();
  }
}
