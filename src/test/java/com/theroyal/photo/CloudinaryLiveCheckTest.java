package com.theroyal.photo;

import static org.assertj.core.api.Assertions.assertThat;

import com.theroyal.photo.dto.PhotoLink;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;

/**
 * Checks the real Cloudinary account end to end (D-148): upload, signed private download, delete.
 * Runs only when {@code APP_STORAGE_CLOUDINARY_API_SECRET} is set for the command (never in CI);
 * needs no database. It writes one small test picture under {@code <folder>/checks/} and deletes
 * it.
 */
@EnabledIfEnvironmentVariable(named = "APP_STORAGE_CLOUDINARY_API_SECRET", matches = ".+")
class CloudinaryLiveCheckTest {

  @Test
  void aPictureIsStoredPrivatelyServedBySignedLinkAndDeleted() throws Exception {
    var props =
        new PhotoStorageProperties(
            System.getenv("APP_STORAGE_CLOUDINARY_CLOUD_NAME"),
            System.getenv("APP_STORAGE_CLOUDINARY_API_KEY"),
            System.getenv("APP_STORAGE_CLOUDINARY_API_SECRET"),
            System.getenv("APP_STORAGE_CLOUDINARY_FOLDER"),
            null,
            null);
    PhotoStorage storage = new CloudinaryPhotoStorage(props);

    // A 3000 x 2000 camera-sized picture, made smaller exactly as an upload would be.
    BufferedImage img = new BufferedImage(3000, 2000, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = img.createGraphics();
    g.setColor(new Color(38, 71, 184));
    g.fillRect(0, 0, 3000, 2000);
    g.setColor(new Color(184, 149, 74));
    g.fillOval(500, 300, 2000, 1400);
    g.dispose();
    ByteArrayOutputStream raw = new ByteArrayOutputStream();
    ImageIO.write(img, "png", raw);
    byte[] stored = PhotoImages.normalise(raw.toByteArray()).jpeg();
    assertThat(stored.length).isLessThan(raw.size());

    String key = "checks/" + UUID.randomUUID() + ".jpg";
    storage.put(key, stored, "image/jpeg");
    try {
      PhotoLink link = storage.link(key);
      HttpResponse<byte[]> got =
          HttpClient.newBuilder()
              .followRedirects(HttpClient.Redirect.NORMAL)
              .build()
              .send(
                  HttpRequest.newBuilder(URI.create(link.url())).GET().build(),
                  HttpResponse.BodyHandlers.ofByteArray());
      assertThat(got.statusCode()).isEqualTo(200);
      BufferedImage back = ImageIO.read(new ByteArrayInputStream(got.body()));
      assertThat(back.getWidth()).isEqualTo(PhotoImages.MAX_SIDE);
      System.out.printf(
          "Cloudinary check: uploaded %d KB (from a %d KB original), downloaded by signed link%n",
          stored.length / 1024, raw.size() / 1024);
    } finally {
      storage.delete(key);
    }
  }
}
