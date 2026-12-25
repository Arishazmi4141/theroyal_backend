package com.theroyal.support;

import com.theroyal.photo.PhotoStorage;
import com.theroyal.photo.dto.PhotoLink;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;

/**
 * Photo storage for integration tests (Q-26): R2 is not configured in tests, so photos are kept in
 * memory. Links have the same shape as signed URLs but point nowhere.
 */
public class InMemoryPhotoStorage implements PhotoStorage {

  public final Map<String, byte[]> objects = new ConcurrentHashMap<>();
  public final Map<String, String> contentTypes = new ConcurrentHashMap<>();

  @Override
  public boolean enabled() {
    return true;
  }

  @Override
  public void put(String key, byte[] bytes, String contentType) {
    objects.put(key, bytes);
    contentTypes.put(key, contentType);
  }

  @Override
  public void delete(String key) {
    objects.remove(key);
    contentTypes.remove(key);
  }

  @Override
  public PhotoLink link(String key) {
    Instant expires = Instant.now().plusSeconds(300);
    return new PhotoLink("https://photos.test/" + key + "?X-Amz-Expires=300", expires);
  }

  /** Imported by {@link IntegrationTest}. */
  @TestConfiguration(proxyBeanMethods = false)
  public static class Config {

    @Bean
    @Primary
    InMemoryPhotoStorage inMemoryPhotoStorage() {
      return new InMemoryPhotoStorage();
    }
  }
}
