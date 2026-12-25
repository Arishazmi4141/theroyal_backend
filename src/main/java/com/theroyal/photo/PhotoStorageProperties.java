package com.theroyal.photo;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Cloudinary settings (owner decision 2026-12-22, replaces Cloudflare R2), from environment
 * variables only (application.yml): {@code APP_STORAGE_CLOUDINARY_CLOUD_NAME}, {@code
 * APP_STORAGE_CLOUDINARY_API_KEY}, {@code APP_STORAGE_CLOUDINARY_API_SECRET}. All empty = photos
 * disabled; some set = start-up fails naming the missing ones.
 *
 * @param folder folder that every photo of this app goes in (keeps a shared account tidy)
 * @param urlTtl how long a signed photo URL stays valid
 * @param apiBase the Cloudinary API origin (tests point it at a local server)
 */
@ConfigurationProperties("app.storage.cloudinary")
public record PhotoStorageProperties(
    String cloudName,
    String apiKey,
    String apiSecret,
    String folder,
    Duration urlTtl,
    String apiBase) {

  public PhotoStorageProperties {
    if (folder == null || folder.isBlank()) {
      folder = "theroyal";
    }
    if (urlTtl == null) {
      urlTtl = Duration.ofMinutes(5);
    }
    if (apiBase == null || apiBase.isBlank()) {
      apiBase = "https://api.cloudinary.com";
    }
  }
}
