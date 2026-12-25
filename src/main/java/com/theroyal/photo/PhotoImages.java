package com.theroyal.photo;

import com.theroyal.common.error.ValidationFailedException;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.Iterator;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageInputStream;
import javax.imageio.stream.ImageOutputStream;

/**
 * Turns an uploaded photo into the stored one (Q-26): JPEG or PNG only (by content, not by name),
 * at most {@link #MAX_BYTES} and {@link #MAX_PIXELS}; decoded with subsampling (a huge image never
 * fills memory), turned upright from its EXIF orientation, scaled so the longer side is at most
 * {@link #MAX_SIDE} and re-encoded as a JPEG. Nothing of the original file is kept, so camera
 * metadata such as the GPS location never reaches storage (DPDP minimisation).
 */
public final class PhotoImages {

  /** Upload limit; phone photos are a few MB. */
  public static final int MAX_BYTES = 5 * 1024 * 1024;

  /** Longer side of a stored portrait photo. */
  public static final int MAX_SIDE = 1024;

  /**
   * Longer side of a stored document picture (an ID card, a payment screenshot), whose small text
   * must stay readable.
   */
  public static final int DOCUMENT_SIDE = 1600;

  /** Largest accepted image: 64 megapixels and 12,000 px a side. */
  static final long MAX_PIXELS = 64L * 1000 * 1000;

  static final int MAX_DIMENSION = 12_000;

  /** JPEG quality of the stored photo (percent). */
  private static final int QUALITY_PERCENT = 85;

  /** The stored photo. */
  public record Processed(byte[] jpeg, int width, int height) {}

  private PhotoImages() {}

  public static Processed normalise(byte[] upload) {
    return normalise(upload, MAX_SIDE);
  }

  /**
   * As {@link #normalise(byte[])}, with the longer side of the stored picture at most {@code
   * maxSide}.
   */
  public static Processed normalise(byte[] upload, int maxSide) {
    if (maxSide < 1) {
      throw new IllegalArgumentException("maxSide must be positive");
    }
    if (upload == null || upload.length == 0) {
      throw invalid("is empty");
    }
    if (upload.length > MAX_BYTES) {
      throw invalid("must be at most " + (MAX_BYTES / (1024 * 1024)) + " MB");
    }
    String format = format(upload);
    if (format == null) {
      throw invalid("must be a JPEG or PNG image");
    }
    BufferedImage decoded = decode(upload, format, maxSide);
    BufferedImage upright =
        orient("jpeg".equals(format) ? exifOrientation(upload) : 1, scale(decoded, maxSide));
    return new Processed(encode(upright), upright.getWidth(), upright.getHeight());
  }

  // ------------------------------------------------------------------ format

  static String format(byte[] b) {
    if (b.length >= 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF) {
      return "jpeg";
    }
    byte[] png = {(byte) 0x89, 'P', 'N', 'G', '\r', '\n', 0x1A, '\n'};
    if (b.length >= png.length) {
      for (int i = 0; i < png.length; i++) {
        if (b[i] != png[i]) {
          return null;
        }
      }
      return "png";
    }
    return null;
  }

  // ------------------------------------------------------------------ decode

  private static BufferedImage decode(byte[] upload, String format, int maxSide) {
    Iterator<ImageReader> readers = ImageIO.getImageReadersByFormatName(format);
    if (!readers.hasNext()) {
      throw invalid("could not be read");
    }
    ImageReader reader = readers.next();
    try (ImageInputStream in = ImageIO.createImageInputStream(new ByteArrayInputStream(upload))) {
      reader.setInput(in, true, true);
      int width = reader.getWidth(0);
      int height = reader.getHeight(0);
      if (width <= 0
          || height <= 0
          || width > MAX_DIMENSION
          || height > MAX_DIMENSION
          || (long) width * height > MAX_PIXELS) {
        throw invalid("is too large (at most " + MAX_DIMENSION + " px a side, 64 megapixels)");
      }
      ImageReadParam param = reader.getDefaultReadParam();
      // Decode at no more than about twice the stored size.
      int step = Math.max(1, ceilDiv(Math.max(width, height), 2 * maxSide));
      param.setSourceSubsampling(step, step, 0, 0);
      return reader.read(0, param);
    } catch (ValidationFailedException e) {
      throw e;
    } catch (IOException | RuntimeException e) {
      // Corrupt data or an unsupported variant (e.g. a CMYK JPEG).
      throw invalid("could not be read as an image");
    } finally {
      reader.dispose();
    }
  }

  // ------------------------------------------------------------------ scale

  /** RGB on white (transparency flattened), longer side at most {@link #MAX_SIDE}. */
  static BufferedImage scale(BufferedImage source) {
    return scale(source, MAX_SIDE);
  }

  /** RGB on white (transparency flattened), longer side at most {@code maxSide}. */
  static BufferedImage scale(BufferedImage source, int maxSide) {
    int w = source.getWidth();
    int h = source.getHeight();
    int longer = Math.max(w, h);
    int targetW = w;
    int targetH = h;
    if (longer > maxSide) {
      targetW = Math.max(1, (int) (((long) w * maxSide + longer / 2) / longer));
      targetH = Math.max(1, (int) (((long) h * maxSide + longer / 2) / longer));
    }
    BufferedImage current = source;
    // Halve first while far too large: one bilinear step from far away looks jagged.
    while (current.getWidth() / 2 >= targetW && current.getHeight() / 2 >= targetH) {
      current = draw(current, current.getWidth() / 2, current.getHeight() / 2);
    }
    return draw(current, targetW, targetH);
  }

  private static BufferedImage draw(BufferedImage source, int w, int h) {
    BufferedImage out = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
    Graphics2D g = out.createGraphics();
    try {
      g.setRenderingHint(
          RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
      g.setRenderingHint(RenderingHints.KEY_RENDERING, RenderingHints.VALUE_RENDER_QUALITY);
      g.setColor(Color.WHITE);
      g.fillRect(0, 0, w, h);
      g.drawImage(source, 0, 0, w, h, null);
    } finally {
      g.dispose();
    }
    return out;
  }

  // ------------------------------------------------------------------ orientation

  /**
   * Applies an EXIF orientation (1–8) so the stored photo is upright without metadata: 2 mirror, 3
   * rotate 180°, 4 flip, 5 transpose, 6 rotate 90° clockwise, 7 transverse, 8 rotate 90°
   * anticlockwise.
   */
  static BufferedImage orient(int orientation, BufferedImage src) {
    if (orientation < 2 || orientation > 8) {
      return src;
    }
    int w = src.getWidth();
    int h = src.getHeight();
    boolean swap = orientation >= 5;
    BufferedImage out = new BufferedImage(swap ? h : w, swap ? w : h, BufferedImage.TYPE_INT_RGB);
    for (int y = 0; y < h; y++) {
      for (int x = 0; x < w; x++) {
        int rgb = src.getRGB(x, y);
        switch (orientation) {
          case 2 -> out.setRGB(w - 1 - x, y, rgb);
          case 3 -> out.setRGB(w - 1 - x, h - 1 - y, rgb);
          case 4 -> out.setRGB(x, h - 1 - y, rgb);
          case 5 -> out.setRGB(y, x, rgb);
          case 6 -> out.setRGB(h - 1 - y, x, rgb);
          case 7 -> out.setRGB(h - 1 - y, w - 1 - x, rgb);
          default -> out.setRGB(y, w - 1 - x, rgb);
        }
      }
    }
    return out;
  }

  /** The EXIF orientation tag of a JPEG, or 1 when there is none or the data is malformed. */
  static int exifOrientation(byte[] jpeg) {
    int pos = 2;
    while (pos + 4 <= jpeg.length) {
      if ((jpeg[pos] & 0xFF) != 0xFF) {
        return 1;
      }
      int marker = jpeg[pos + 1] & 0xFF;
      if (marker == 0xD9 || marker == 0xDA) {
        return 1; // end of image, or image data: no EXIF before it
      }
      int length = u16(jpeg, pos + 2, false);
      if (length < 2 || pos + 2 + length > jpeg.length) {
        return 1;
      }
      int start = pos + 4;
      if (marker == 0xE1
          && length >= 8
          && jpeg[start] == 'E'
          && jpeg[start + 1] == 'x'
          && jpeg[start + 2] == 'i'
          && jpeg[start + 3] == 'f'
          && jpeg[start + 4] == 0
          && jpeg[start + 5] == 0) {
        return tiffOrientation(jpeg, start + 6, pos + 2 + length);
      }
      pos += 2 + length;
    }
    return 1;
  }

  private static int tiffOrientation(byte[] b, int tiff, int end) {
    if (tiff + 8 > end) {
      return 1;
    }
    boolean little;
    if (b[tiff] == 'I' && b[tiff + 1] == 'I') {
      little = true;
    } else if (b[tiff] == 'M' && b[tiff + 1] == 'M') {
      little = false;
    } else {
      return 1;
    }
    if (u16(b, tiff + 2, little) != 42) {
      return 1;
    }
    long ifd = u32(b, tiff + 4, little);
    if (ifd < 8 || tiff + ifd + 2 > end) {
      return 1;
    }
    int entries = tiff + (int) ifd;
    int count = u16(b, entries, little);
    for (int i = 0; i < count; i++) {
      int entry = entries + 2 + i * 12;
      if (entry + 12 > end) {
        return 1;
      }
      if (u16(b, entry, little) == 0x0112 && u16(b, entry + 2, little) == 3) {
        int value = u16(b, entry + 8, little);
        return value >= 1 && value <= 8 ? value : 1;
      }
    }
    return 1;
  }

  private static int u16(byte[] b, int at, boolean little) {
    int first = b[at] & 0xFF;
    int second = b[at + 1] & 0xFF;
    return little ? first | (second << 8) : (first << 8) | second;
  }

  private static long u32(byte[] b, int at, boolean little) {
    long hi = u16(b, little ? at + 2 : at, little);
    long lo = u16(b, little ? at : at + 2, little);
    return (hi << 16) | lo;
  }

  // ------------------------------------------------------------------ encode

  private static byte[] encode(BufferedImage image) {
    ImageWriter writer = ImageIO.getImageWritersByFormatName("jpeg").next();
    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
    try (ImageOutputStream out = ImageIO.createImageOutputStream(bytes)) {
      writer.setOutput(out);
      ImageWriteParam param = writer.getDefaultWriteParam();
      param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
      param.setCompressionQuality(QUALITY_PERCENT / 100f);
      writer.write(null, new IIOImage(image, null, null), param);
    } catch (IOException e) {
      throw new IllegalStateException("JPEG encoding failed", e);
    } finally {
      writer.dispose();
    }
    return bytes.toByteArray();
  }

  private static int ceilDiv(int a, int b) {
    return (a + b - 1) / b;
  }

  private static ValidationFailedException invalid(String message) {
    return ValidationFailedException.of("file", message);
  }
}
