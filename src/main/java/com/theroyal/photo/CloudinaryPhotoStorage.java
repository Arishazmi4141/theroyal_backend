package com.theroyal.photo;

import com.theroyal.photo.dto.PhotoLink;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Photos on Cloudinary (owner decision 2026-12-22, replaces Cloudflare R2), through its signed REST
 * API with the JDK HTTP client (no SDK). Every photo is uploaded as {@code type=authenticated}, so
 * Cloudinary never serves it without a signature; reads get a private download URL that expires
 * after {@code urlTtl} (5 minutes, as before). The public id is {@code <folder>/<key without
 * .jpg>}; the key stored in the database is unchanged. Errors become a 503 without any detail from
 * Cloudinary. The API secret is only used to sign and never leaves the backend.
 */
final class CloudinaryPhotoStorage implements PhotoStorage {

  private static final Logger log = LoggerFactory.getLogger(CloudinaryPhotoStorage.class);
  private static final String TYPE = "authenticated";
  private static final String FORMAT = "jpg";

  private final HttpClient http;
  private final Clock clock;
  private final String api;
  private final String apiKey;
  private final String apiSecret;
  private final String folder;
  private final Duration ttl;

  CloudinaryPhotoStorage(PhotoStorageProperties p) {
    this(p, Clock.systemUTC());
  }

  CloudinaryPhotoStorage(PhotoStorageProperties p, Clock clock) {
    this.http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    this.clock = clock;
    this.api = p.apiBase().trim().replaceAll("/+$", "") + "/v1_1/" + p.cloudName().trim();
    this.apiKey = p.apiKey().trim();
    this.apiSecret = p.apiSecret().trim();
    this.folder = p.folder().trim().replaceAll("^/+|/+$", "");
    this.ttl = p.urlTtl();
  }

  @Override
  public boolean enabled() {
    return true;
  }

  @Override
  public void put(String key, byte[] bytes, String contentType) {
    Map<String, String> params = new TreeMap<>();
    params.put("public_id", publicId(key));
    params.put("type", TYPE);
    params.put("overwrite", "false");
    params.put("timestamp", now());
    sign(params);
    String boundary = "----royal" + UUID.randomUUID();
    ByteArrayOutputStream body = new ByteArrayOutputStream();
    for (Map.Entry<String, String> e : params.entrySet()) {
      write(
          body,
          "--"
              + boundary
              + "\r\nContent-Disposition: form-data; name=\""
              + e.getKey()
              + "\"\r\n\r\n"
              + e.getValue()
              + "\r\n");
    }
    write(
        body,
        "--"
            + boundary
            + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"photo.jpg\"\r\n"
            + "Content-Type: "
            + contentType
            + "\r\n\r\n");
    body.writeBytes(bytes);
    write(body, "\r\n--" + boundary + "--\r\n");
    send(
        "store",
        HttpRequest.newBuilder(URI.create(api + "/image/upload"))
            .timeout(Duration.ofSeconds(30))
            .header("Content-Type", "multipart/form-data; boundary=" + boundary)
            .POST(HttpRequest.BodyPublishers.ofByteArray(body.toByteArray()))
            .build());
  }

  @Override
  public void delete(String key) {
    Map<String, String> params = new TreeMap<>();
    params.put("public_id", publicId(key));
    params.put("type", TYPE);
    params.put("invalidate", "true");
    params.put("timestamp", now());
    sign(params);
    send(
        "delete",
        HttpRequest.newBuilder(URI.create(api + "/image/destroy"))
            .timeout(Duration.ofSeconds(20))
            .header("Content-Type", "application/x-www-form-urlencoded")
            .POST(HttpRequest.BodyPublishers.ofString(query(params)))
            .build());
  }

  /** A private download URL, valid for {@code urlTtl}; signed, so it cannot be altered. */
  @Override
  public PhotoLink link(String key) {
    Instant expires = clock.instant().plus(ttl);
    Map<String, String> params = new TreeMap<>();
    params.put("public_id", publicId(key));
    params.put("format", FORMAT);
    params.put("type", TYPE);
    params.put("timestamp", now());
    params.put("expires_at", Long.toString(expires.getEpochSecond()));
    sign(params);
    return new PhotoLink(api + "/image/download?" + query(params), expires);
  }

  // ------------------------------------------------------------------ helpers

  /** {@code customers/<id>/<uuid>.jpg} → {@code <folder>/customers/<id>/<uuid>}. */
  String publicId(String key) {
    String id = key.endsWith(".jpg") ? key.substring(0, key.length() - 4) : key;
    return folder.isEmpty() ? id : folder + "/" + id;
  }

  private String now() {
    return Long.toString(clock.instant().getEpochSecond());
  }

  /**
   * Cloudinary's signature: the parameters sorted by name as {@code a=1&b=2}, followed by the API
   * secret, hashed with SHA-1 (the account default). Adds {@code signature} and {@code api_key}.
   */
  private void sign(Map<String, String> params) {
    params.put("signature", signature(params, apiSecret));
    params.put("api_key", apiKey);
  }

  static String signature(Map<String, String> params, String secret) {
    String toSign =
        new TreeMap<>(params)
            .entrySet().stream()
                .filter(e -> e.getValue() != null && !e.getValue().isEmpty())
                .map(e -> e.getKey() + "=" + e.getValue())
                .collect(Collectors.joining("&"));
    try {
      byte[] digest =
          MessageDigest.getInstance("SHA-1")
              .digest((toSign + secret).getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-1 is not available", e);
    }
  }

  private static String query(Map<String, String> params) {
    return params.entrySet().stream()
        .map(e ->
            URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)
                + "="
                + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
        .collect(Collectors.joining("&"));
  }

  private static void write(ByteArrayOutputStream out, String text) {
    out.writeBytes(text.getBytes(StandardCharsets.UTF_8));
  }

  private void send(String action, HttpRequest request) {
    HttpResponse<Void> response;
    try {
      response = http.send(request, HttpResponse.BodyHandlers.discarding());
    } catch (IOException e) {
      throw unavailable(action, e.getClass().getSimpleName());
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      throw unavailable(action, "interrupted");
    }
    if (response.statusCode() / 100 != 2) {
      throw unavailable(action, "HTTP " + response.statusCode());
    }
  }

  private static PhotoStorageUnavailableException unavailable(String action, String why) {
    // Never Cloudinary's message: it can echo request details.
    log.warn("Photo storage could not {} an object ({})", action, why);
    return new PhotoStorageUnavailableException(
        "PHOTO_STORAGE_UNAVAILABLE", "Photo storage is not reachable right now; try again");
  }
}
