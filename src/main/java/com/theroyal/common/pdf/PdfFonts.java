package com.theroyal.common.pdf;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import org.openpdf.text.DocumentException;
import org.openpdf.text.pdf.BaseFont;

/**
 * Noto Sans (SIL OFL, {@code fonts/OFL.txt}) embedded in every PDF the backend writes: the built-in
 * PDF fonts have no ₹ glyph (D-67).
 */
public final class PdfFonts {

  public static final String REGULAR = "fonts/NotoSans-Regular.ttf";
  public static final String BOLD = "fonts/NotoSans-Bold.ttf";

  private PdfFonts() {}

  /** Loads a bundled TrueType font as an embedded, Unicode (Identity-H) PDF font. */
  public static BaseFont load(String path) {
    try (InputStream in = PdfFonts.class.getClassLoader().getResourceAsStream(path)) {
      if (in == null) {
        throw new IllegalStateException("missing font " + path);
      }
      return BaseFont.createFont(
          path, BaseFont.IDENTITY_H, BaseFont.EMBEDDED, true, in.readAllBytes(), null);
    } catch (IOException e) {
      throw new UncheckedIOException(e);
    } catch (DocumentException e) {
      throw new IllegalStateException("font " + path + " cannot be loaded", e);
    }
  }
}
