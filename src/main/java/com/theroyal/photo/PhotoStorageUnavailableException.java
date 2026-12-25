package com.theroyal.photo;

import com.theroyal.common.error.ApiException;
import org.springframework.http.HttpStatus;

/** Photo storage is not configured or did not answer → HTTP 503 (the rest of the app works). */
public class PhotoStorageUnavailableException extends ApiException {

  private static final long serialVersionUID = 1L;

  public PhotoStorageUnavailableException(String code, String message) {
    super(HttpStatus.SERVICE_UNAVAILABLE, code, message);
  }

  static PhotoStorageUnavailableException notConfigured() {
    return new PhotoStorageUnavailableException(
        "PHOTO_STORAGE_NOT_CONFIGURED", "Photo storage is not set up yet");
  }
}
