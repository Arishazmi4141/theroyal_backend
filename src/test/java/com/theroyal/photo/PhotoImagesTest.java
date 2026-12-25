package com.theroyal.photo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.theroyal.common.error.ValidationFailedException;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.zip.CRC32;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class PhotoImagesTest {

  static void refused(byte[] upload, String text) {
    assertThatThrownBy(() -> PhotoImages.normalise(upload))
        .isInstanceOfSatisfying(
            ValidationFailedException.class,
            e -> {
              assertThat(e.details().get(0).field()).isEqualTo("file");
              assertThat(e.details().get(0).message()).contains(text);
            });
  }

  static byte[] image(String format, BufferedImage img) throws IOException {
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    ImageIO.write(img, format, out);
    return out.toByteArray();
  }

  /** Left half red, right half blue. */
  static BufferedImage halves(int w, int h, int type) {
    BufferedImage img = new BufferedImage(w, h, type);
    Graphics2D g = img.createGraphics();
    g.setColor(Color.RED);
    g.fillRect(0, 0, w / 2, h);
    g.setColor(Color.BLUE);
    g.fillRect(w / 2, 0, w - w / 2, h);
    g.dispose();
    return img;
  }

  static BufferedImage read(byte[] jpeg) throws IOException {
    return ImageIO.read(new ByteArrayInputStream(jpeg));
  }

  static boolean reddish(int rgb) {
    return ((rgb >> 16) & 0xFF) > 200 && (rgb & 0xFF) < 60;
  }

  static boolean bluish(int rgb) {
    return (rgb & 0xFF) > 200 && ((rgb >> 16) & 0xFF) < 60;
  }

  /** A JPEG with an EXIF APP1 segment holding only the orientation tag. */
  static byte[] withOrientation(byte[] jpeg, int orientation, boolean little) {
    ByteBuffer tiff = ByteBuffer.allocate(26);
    tiff.order(little ? java.nio.ByteOrder.LITTLE_ENDIAN : java.nio.ByteOrder.BIG_ENDIAN);
    tiff.put(little ? (byte) 'I' : (byte) 'M').put(little ? (byte) 'I' : (byte) 'M');
    tiff.putShort((short) 42).putInt(8); // header, IFD0 at offset 8
    tiff.putShort((short) 1); // one entry
    tiff.putShort((short) 0x0112).putShort((short) 3).putInt(1);
    tiff.putShort((short) orientation).putShort((short) 0);
    tiff.putInt(0); // no next IFD
    byte[] exif = "Exif\0\0".getBytes(StandardCharsets.ISO_8859_1);
    int length = 2 + exif.length + tiff.capacity();
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    out.write(jpeg, 0, 2); // SOI
    out.write(0xFF);
    out.write(0xE1);
    out.write(length >> 8);
    out.write(length & 0xFF);
    out.writeBytes(exif);
    out.writeBytes(tiff.array());
    out.write(jpeg, 2, jpeg.length - 2);
    return out.toByteArray();
  }

  @Test
  void onlyJpegAndPngWithinTheLimits() throws IOException {
    refused(new byte[0], "empty");
    refused("GIF89a......".getBytes(StandardCharsets.UTF_8), "JPEG or PNG");
    byte[] gif = image("gif", halves(10, 10, BufferedImage.TYPE_INT_RGB));
    refused(gif, "");
    byte[] tooBig = new byte[PhotoImages.MAX_BYTES + 1];
    tooBig[0] = (byte) 0xFF;
    tooBig[1] = (byte) 0xD8;
    tooBig[2] = (byte) 0xFF;
    refused(tooBig, "5 MB");
    // A JPEG signature followed by garbage.
    byte[] corrupt = {(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 1, 2, 3, 4, 5, 6, 7};
    refused(corrupt, "could not be read");
  }

  @Test
  void aHugeImageIsRefusedFromItsHeaderAlone() throws IOException {
    // A PNG whose header claims 20,000 × 20,000 px (a decompression bomb is never decoded).
    ByteArrayOutputStream png = new ByteArrayOutputStream();
    png.writeBytes(new byte[] {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'});
    ByteBuffer ihdr = ByteBuffer.allocate(17);
    ihdr.put("IHDR".getBytes(StandardCharsets.US_ASCII)).putInt(20_000).putInt(20_000);
    ihdr.put((byte) 8).put((byte) 2).put((byte) 0).put((byte) 0).put((byte) 0);
    CRC32 crc = new CRC32();
    crc.update(ihdr.array());
    png.writeBytes(ByteBuffer.allocate(4).putInt(13).array());
    png.writeBytes(ihdr.array());
    png.writeBytes(ByteBuffer.allocate(4).putInt((int) crc.getValue()).array());
    refused(png.toByteArray(), "too large");
  }

  @Test
  void aTransparentPngBecomesAJpegOnWhite() throws IOException {
    BufferedImage img = new BufferedImage(300, 200, BufferedImage.TYPE_INT_ARGB);
    Graphics2D g = img.createGraphics();
    g.setColor(Color.RED);
    g.fillRect(0, 0, 150, 200); // right half stays transparent
    g.dispose();
    PhotoImages.Processed p = PhotoImages.normalise(image("png", img));
    assertThat(PhotoImages.format(p.jpeg())).isEqualTo("jpeg");
    assertThat(p.width()).isEqualTo(300);
    assertThat(p.height()).isEqualTo(200);
    BufferedImage out = read(p.jpeg());
    assertThat(reddish(out.getRGB(10, 100))).isTrue();
    int right = out.getRGB(290, 100);
    assertThat((right >> 16) & 0xFF).isGreaterThan(240);
    assertThat(right & 0xFF).isGreaterThan(240);
  }

  @Test
  void aLargePhotoIsScaledToTheMaximumSide() throws IOException {
    PhotoImages.Processed p =
        PhotoImages.normalise(image("jpeg", halves(3000, 1500, BufferedImage.TYPE_INT_RGB)));
    assertThat(p.width()).isEqualTo(PhotoImages.MAX_SIDE);
    assertThat(p.height()).isEqualTo(512);
    BufferedImage out = read(p.jpeg());
    assertThat(out.getWidth()).isEqualTo(1024);
    assertThat(reddish(out.getRGB(100, 256))).isTrue();
    assertThat(bluish(out.getRGB(900, 256))).isTrue();
    PhotoImages.Processed tall =
        PhotoImages.normalise(image("png", halves(500, 4001, BufferedImage.TYPE_INT_RGB)));
    assertThat(tall.height()).isEqualTo(1024);
    assertThat(tall.width()).isEqualTo(128);
  }

  @Test
  void aDocumentPictureKeepsALargerSideSoItsTextStaysReadable() throws IOException {
    // A phone screenshot (1080 x 2400) is stored at 1600 px, not squeezed to 1024.
    PhotoImages.Processed screenshot =
        PhotoImages.normalise(
            image("png", halves(1080, 2400, BufferedImage.TYPE_INT_RGB)),
            PhotoImages.DOCUMENT_SIDE);
    assertThat(screenshot.height()).isEqualTo(1600);
    assertThat(screenshot.width()).isEqualTo(720);
    assertThat(read(screenshot.jpeg()).getHeight()).isEqualTo(1600);
    // A small one is never enlarged.
    PhotoImages.Processed small =
        PhotoImages.normalise(
            image("jpeg", halves(800, 600, BufferedImage.TYPE_INT_RGB)), PhotoImages.DOCUMENT_SIDE);
    assertThat(small.width()).isEqualTo(800);
    assertThat(small.height()).isEqualTo(600);
  }

  @Test
  void exifOrientationIsAppliedAndTheMetadataDropped() throws IOException {
    byte[] plain = image("jpeg", halves(400, 200, BufferedImage.TYPE_INT_RGB));
    assertThat(PhotoImages.exifOrientation(plain)).isEqualTo(1);
    for (boolean little : new boolean[] {false, true}) {
      byte[] rotated = withOrientation(plain, 6, little);
      assertThat(PhotoImages.exifOrientation(rotated)).isEqualTo(6);
      PhotoImages.Processed p = PhotoImages.normalise(rotated);
      // Rotated 90° clockwise: the red left half is now on top.
      assertThat(p.width()).isEqualTo(200);
      assertThat(p.height()).isEqualTo(400);
      BufferedImage out = read(p.jpeg());
      assertThat(reddish(out.getRGB(100, 50))).isTrue();
      assertThat(bluish(out.getRGB(100, 350))).isTrue();
      String text = new String(p.jpeg(), StandardCharsets.ISO_8859_1);
      assertThat(text).doesNotContain("Exif");
    }
    assertThat(PhotoImages.exifOrientation(withOrientation(plain, 8, false))).isEqualTo(8);
    assertThat(PhotoImages.exifOrientation(withOrientation(plain, 9, true))).isEqualTo(1);
    // Truncated EXIF data is ignored rather than trusted.
    byte[] truncated = java.util.Arrays.copyOf(withOrientation(plain, 6, false), 30);
    assertThat(PhotoImages.exifOrientation(truncated)).isEqualTo(1);
  }

  @Test
  void everyOrientationMapsTheCornersCorrectly() {
    BufferedImage src = new BufferedImage(3, 2, BufferedImage.TYPE_INT_RGB);
    src.setRGB(0, 0, 0x010101); // top-left marker
    int[][] expected = { // orientation → where the top-left pixel ends up (x, y) and size
      {1, 0, 0, 3, 2},
      {2, 2, 0, 3, 2},
      {3, 2, 1, 3, 2},
      {4, 0, 1, 3, 2},
      {5, 0, 0, 2, 3},
      {6, 1, 0, 2, 3},
      {7, 1, 2, 2, 3},
      {8, 0, 2, 2, 3},
    };
    for (int[] e : expected) {
      BufferedImage out = PhotoImages.orient(e[0], src);
      assertThat(out.getWidth()).as("orientation %d width", e[0]).isEqualTo(e[3]);
      assertThat(out.getHeight()).as("orientation %d height", e[0]).isEqualTo(e[4]);
      assertThat(out.getRGB(e[1], e[2]) & 0xFFFFFF).as("orientation %d", e[0]).isEqualTo(0x010101);
    }
  }
}
