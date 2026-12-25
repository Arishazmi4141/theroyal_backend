package com.theroyal.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.bucket4j.Bandwidth;
import io.github.bucket4j.Bucket;
import io.github.bucket4j.ConsumptionProbe;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.springframework.stereotype.Component;

/**
 * In-memory token buckets (docs/08 §6). Single instance only: if the API is ever scaled out, move
 * the buckets to a shared store. Keys are namespaced, e.g. {@code login:ip:203.0.113.5}.
 */
@Component
public class RateLimiter {

  private final Cache<String, Bucket> buckets =
      Caffeine.newBuilder().expireAfterAccess(Duration.ofMinutes(10)).maximumSize(100_000).build();

  /**
   * Takes one token from the bucket {@code key} that allows {@code perMinute} requests per minute.
   *
   * @throws RateLimitedException when the bucket is empty
   */
  public void consume(String key, int perMinute) {
    Bucket bucket =
        buckets.get(
            key + "@" + perMinute,
            k ->
                Bucket.builder()
                    .addLimit(
                        Bandwidth.builder()
                            .capacity(perMinute)
                            .refillGreedy(perMinute, Duration.ofMinutes(1))
                            .build())
                    .build());
    ConsumptionProbe probe = bucket.tryConsumeAndReturnRemaining(1);
    if (!probe.isConsumed()) {
      throw new RateLimitedException(
          TimeUnit.NANOSECONDS.toSeconds(probe.getNanosToWaitForRefill()) + 1);
    }
  }
}
