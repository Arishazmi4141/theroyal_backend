package com.theroyal.photo;

import java.util.ArrayList;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Chooses the photo storage from the Cloudinary settings (Q-26, replaced R2 on 2026-12-22). */
@Configuration
@EnableConfigurationProperties(PhotoStorageProperties.class)
public class PhotoStorageConfig {

  private static final Logger log = LoggerFactory.getLogger(PhotoStorageConfig.class);

  @Bean(destroyMethod = "")
  PhotoStorage photoStorage(PhotoStorageProperties props) {
    return select(props);
  }

  /** All settings blank → disabled; all set → Cloudinary; anything in between fails. */
  static PhotoStorage select(PhotoStorageProperties p) {
    List<String> missing = new ArrayList<>();
    int given = 0;
    given += check(p.cloudName(), "APP_STORAGE_CLOUDINARY_CLOUD_NAME", missing);
    given += check(p.apiKey(), "APP_STORAGE_CLOUDINARY_API_KEY", missing);
    given += check(p.apiSecret(), "APP_STORAGE_CLOUDINARY_API_SECRET", missing);
    if (given == 0) {
      log.info("Photo storage is not configured; photo uploads are disabled");
      return new DisabledPhotoStorage();
    }
    if (!missing.isEmpty()) {
      throw new IllegalStateException(
          "Photo storage is partly configured; also set " + String.join(", ", missing));
    }
    if (p.urlTtl().isNegative() || p.urlTtl().isZero() || p.urlTtl().toMinutes() > 60) {
      throw new IllegalStateException(
          "app.storage.cloudinary.url-ttl must be between 1 s and 60 min");
    }
    if (!p.cloudName().trim().matches("[A-Za-z0-9_-]{1,100}")) {
      throw new IllegalStateException(
          "APP_STORAGE_CLOUDINARY_CLOUD_NAME is not a valid cloud name");
    }
    log.info("Photo storage: Cloudinary configured");
    return new CloudinaryPhotoStorage(p);
  }

  private static int check(String value, String name, List<String> missing) {
    if (blank(value)) {
      missing.add(name);
      return 0;
    }
    return 1;
  }

  private static boolean blank(String value) {
    return value == null || value.isBlank();
  }
}
