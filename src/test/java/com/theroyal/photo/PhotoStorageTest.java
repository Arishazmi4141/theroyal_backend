package com.theroyal.photo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.HttpServer;
import com.theroyal.common.error.ApiException;
import com.theroyal.photo.dto.PhotoLink;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/** Storage selection (Q-26) and the Cloudinary client against a local stand-in for its API. */
class PhotoStorageTest {

  record Request(String method, String path, String contentType, byte[] body) {
    String text() {
      return new String(body, StandardCharsets.ISO_8859_1);
    }
  }

  static final Instant NOW = Instant.parse("2026-12-22T10:00:00Z");
  static final String SECRET = "secret-value-123";

  HttpServer server;
  final List<Request> requests = new CopyOnWriteArrayList<>();
  final AtomicInteger status = new AtomicInteger(200);

  @BeforeEach
  void start() throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    server.createContext(
        "/",
        exchange -> {
          requests.add(
              new Request(
                  exchange.getRequestMethod(),
                  exchange.getRequestURI().getPath(),
                  exchange.getRequestHeaders().getFirst("Content-Type"),
                  exchange.getRequestBody().readAllBytes()));
          byte[] answer = "{\"result\":\"ok\"}".getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(status.get(), answer.length);
          exchange.getResponseBody().write(answer);
          exchange.close();
        });
    server.start();
  }

  @AfterEach
  void stop() {
    server.stop(0);
  }

  PhotoStorageProperties props(String apiBase) {
    return new PhotoStorageProperties(
        "royal-cloud", "123456789012345", SECRET, null, Duration.ofMinutes(5), apiBase);
  }

  CloudinaryPhotoStorage storage() {
    return new CloudinaryPhotoStorage(
        props("http://127.0.0.1:" + server.getAddress().getPort()),
        Clock.fixed(NOW, ZoneOffset.UTC));
  }

  /** Form fields of a multipart body (text parts only). */
  static Map<String, String> multipartFields(String body) {
    Map<String, String> fields = new LinkedHashMap<>();
    for (String part : body.split("--+royal[^\r\n]*\r\n")) {
      java.util.regex.Matcher m =
          java.util.regex.Pattern.compile(
                  "name=\"([^\"]+)\"\r\n\r\n(.*?)\r\n", java.util.regex.Pattern.DOTALL)
              .matcher(part);
      if (m.find()) {
        fields.put(m.group(1), m.group(2));
      }
    }
    return fields;
  }

  static Map<String, String> query(String q) {
    Map<String, String> m = new TreeMap<>();
    for (String pair : q.split("&")) {
      String[] kv = pair.split("=", 2);
      m.put(
          URLDecoder.decode(kv[0], StandardCharsets.UTF_8),
          URLDecoder.decode(kv[1], StandardCharsets.UTF_8));
    }
    return m;
  }

  /** The signature over every field except file, api_key and signature itself. */
  static String expectedSignature(Map<String, String> fields) {
    Map<String, String> signed = new TreeMap<>(fields);
    signed.remove("api_key");
    signed.remove("signature");
    signed.remove("file");
    return CloudinaryPhotoStorage.signature(signed, SECRET);
  }

  @Test
  void theSignatureMatchesCloudinarysDocumentedExample() {
    // https://cloudinary.com/documentation/authentication_signatures (example with secret "abcd").
    Map<String, String> params = new TreeMap<>();
    params.put("eager", "w_400,h_300,c_pad|w_260,h_200,c_crop");
    params.put("public_id", "sample_image");
    params.put("timestamp", "1315060510");
    assertThat(CloudinaryPhotoStorage.signature(params, "abcd"))
        .isEqualTo("bfd09f95f331f558cbd1320e67aa8d488770583e");
  }

  @Test
  void blankSettingsDisablePhotosAndPartialSettingsFailFast() {
    PhotoStorage none =
        PhotoStorageConfig.select(new PhotoStorageProperties("", " ", null, null, null, null));
    assertThat(none.enabled()).isFalse();
    assertThatThrownBy(() -> none.link("customers/x.jpg"))
        .isInstanceOf(PhotoStorageUnavailableException.class)
        .extracting(e -> ((ApiException) e).code())
        .isEqualTo("PHOTO_STORAGE_NOT_CONFIGURED");

    assertThatThrownBy(() ->
            PhotoStorageConfig.select(
                new PhotoStorageProperties("cloud", "KEY123", "", null, null, null)))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("APP_STORAGE_CLOUDINARY_API_SECRET")
        .hasMessageNotContaining("KEY123");
    assertThatThrownBy(() ->
            PhotoStorageConfig.select(
                new PhotoStorageProperties("a", "b", "c", null, Duration.ofHours(2), null)))
        .hasMessageContaining("url-ttl");
    assertThatThrownBy(() ->
            PhotoStorageConfig.select(
                new PhotoStorageProperties("bad/cloud", "b", "c", null, null, null)))
        .hasMessageContaining("cloud name");

    PhotoStorage cloudinary = PhotoStorageConfig.select(props(null));
    assertThat(cloudinary).isInstanceOf(CloudinaryPhotoStorage.class);
    assertThat(cloudinary.enabled()).isTrue();
    assertThat(cloudinary.link("customers/a/b.jpg").url())
        .startsWith("https://api.cloudinary.com/v1_1/royal-cloud/image/download?");
  }

  @Test
  void uploadsAreSignedAuthenticatedAndInTheAppFolder() {
    CloudinaryPhotoStorage storage = storage();
    byte[] jpeg = "jpeg-bytes".getBytes(StandardCharsets.US_ASCII);
    storage.put("customers/c1/p1.jpg", jpeg, "image/jpeg");

    Request put = requests.get(0);
    assertThat(put.method()).isEqualTo("POST");
    assertThat(put.path()).isEqualTo("/v1_1/royal-cloud/image/upload");
    assertThat(put.contentType()).startsWith("multipart/form-data; boundary=");
    Map<String, String> fields = multipartFields(put.text());
    assertThat(fields)
        .containsEntry("public_id", "theroyal/customers/c1/p1")
        .containsEntry("type", "authenticated")
        .containsEntry("overwrite", "false")
        .containsEntry("timestamp", Long.toString(NOW.getEpochSecond()))
        .containsEntry("api_key", "123456789012345");
    assertThat(fields.get("signature")).isEqualTo(expectedSignature(fields));
    assertThat(put.text())
        .contains(
            "name=\"file\"; filename=\"photo.jpg\"\r\nContent-Type: image/jpeg\r\n\r\njpeg-bytes")
        .doesNotContain(SECRET);
  }

  @Test
  void deletesAreSignedAndInvalidateCachedCopies() {
    CloudinaryPhotoStorage storage = storage();
    storage.delete("loans/l1/p1.jpg");
    Request del = requests.get(0);
    assertThat(del.path()).isEqualTo("/v1_1/royal-cloud/image/destroy");
    assertThat(del.contentType()).isEqualTo("application/x-www-form-urlencoded");
    Map<String, String> fields = query(del.text());
    assertThat(fields)
        .containsEntry("public_id", "theroyal/loans/l1/p1")
        .containsEntry("type", "authenticated")
        .containsEntry("invalidate", "true");
    assertThat(fields.get("signature")).isEqualTo(expectedSignature(fields));
    assertThat(del.text()).doesNotContain(SECRET);
  }

  @Test
  void linksArePrivateDownloadsThatExpireAfterFiveMinutes() {
    PhotoLink link = storage().link("nominee-ids/c1/p1.jpg");
    URI url = URI.create(link.url());
    assertThat(url.getPath()).isEqualTo("/v1_1/royal-cloud/image/download");
    Map<String, String> params = query(url.getRawQuery());
    assertThat(params)
        .containsEntry("public_id", "theroyal/nominee-ids/c1/p1")
        .containsEntry("format", "jpg")
        .containsEntry("type", "authenticated")
        .containsEntry("expires_at", Long.toString(NOW.plusSeconds(300).getEpochSecond()));
    assertThat(params.get("signature")).isEqualTo(expectedSignature(params));
    assertThat(link.url()).doesNotContain(SECRET);
    assertThat(link.expiresAt()).isEqualTo(NOW.plusSeconds(300));
    assertThat(requests).isEmpty(); // signing a link needs no call to Cloudinary
  }

  @Test
  void cloudinaryErrorsBecomeA503WithoutDetails() {
    CloudinaryPhotoStorage storage = storage();
    status.set(401);
    assertThatThrownBy(() -> storage.put("customers/c1/p2.jpg", new byte[] {1}, "image/jpeg"))
        .isInstanceOf(PhotoStorageUnavailableException.class)
        .extracting(e -> ((ApiException) e).code())
        .isEqualTo("PHOTO_STORAGE_UNAVAILABLE");
    status.set(500);
    assertThatThrownBy(() -> storage.delete("customers/c1/p2.jpg"))
        .isInstanceOf(PhotoStorageUnavailableException.class);
    server.stop(0);
    assertThatThrownBy(() -> storage.put("customers/c1/p3.jpg", new byte[] {1}, "image/jpeg"))
        .isInstanceOf(PhotoStorageUnavailableException.class);
  }
}
