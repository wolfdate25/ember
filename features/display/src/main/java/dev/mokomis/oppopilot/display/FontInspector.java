// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.display;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;
import javax.xml.parsers.DocumentBuilderFactory;
import org.w3c.dom.Document;

/**
 * Pure-Java TrueType/OpenType (SFNT) font inspector and ColorOS font XML patcher.
 *
 * <p>Validates font headers, variable-font axes ({@code fvar}: {@code wght}, {@code ital}) and
 * Unicode glyph coverage ({@code cmap}: Hangul + Latin) before touching any system mount, so broken
 * files or English-only fonts cannot blank out Korean UI text.
 */
public final class FontInspector {
  private FontInspector() {}

  public static final String SCOPE_ALL = "all";
  public static final String SCOPE_KOREAN = "korean";
  public static final String SCOPE_LATIN = "latin";

  private static final int[] HANGUL_SAMPLES = {0xAC00, 0xD55C, 0xAE00, 0xB2E4}; // 가, 한, 글, 다
  private static final int[] LATIN_SAMPLES = {'A', 'a', '0', '9'};

  public static final class Info {
    public final String format; // "TTF" or "OTF"
    public final boolean hasWghtAxis;
    public final boolean hasItalAxis;
    public final boolean hasKorean;
    public final boolean hasLatin;
    public final long sizeBytes;

    public Info(
        String format,
        boolean hasWghtAxis,
        boolean hasItalAxis,
        boolean hasKorean,
        boolean hasLatin,
        long sizeBytes) {
      this.format = format;
      this.hasWghtAxis = hasWghtAxis;
      this.hasItalAxis = hasItalAxis;
      this.hasKorean = hasKorean;
      this.hasLatin = hasLatin;
      this.sizeBytes = sizeBytes;
    }

    public String summary() {
      String axes =
          hasWghtAxis ? (hasItalAxis ? "Variable (wght, ital)" : "Variable (wght)") : "Static";
      return format
          + " · "
          + axes
          + " · Korean: "
          + (hasKorean ? "Yes" : "No")
          + " · Latin: "
          + (hasLatin ? "Yes" : "No");
    }
  }

  public static boolean validScope(String scope) {
    return SCOPE_ALL.equals(scope) || SCOPE_KOREAN.equals(scope) || SCOPE_LATIN.equals(scope);
  }

  public static void checkScope(String scope) {
    if (!validScope(scope)) throw new IllegalArgumentException("Unsupported font scope: " + scope);
  }

  public static String scopeLabel(String scope) {
    if (SCOPE_KOREAN.equals(scope)) return "Korean only";
    if (SCOPE_LATIN.equals(scope)) return "Latin only";
    return "Korean + Latin";
  }

  public static void checkCompatibility(Info info, String scope) {
    checkScope(scope);
    if (info == null) throw new IllegalArgumentException("Inspect a valid font file first.");
    if ((SCOPE_ALL.equals(scope) || SCOPE_KOREAN.equals(scope)) && !info.hasKorean) {
      throw new IllegalArgumentException(
          "This font does not contain Korean (Hangul) glyphs. Choose 'Latin only' or pick a font"
              + " with Korean support.");
    }
    if ((SCOPE_ALL.equals(scope) || SCOPE_LATIN.equals(scope)) && !info.hasLatin) {
      throw new IllegalArgumentException(
          "This font does not contain basic Latin glyphs. Choose 'Korean only' or pick a font with"
              + " Latin support.");
    }
  }

  /** Inspects a single-face TTF or OTF font file. Rejects TTC collections and invalid files. */
  public static Info inspect(File file) throws IOException {
    if (file == null || !file.isFile()) throw new IOException("Font file not found.");
    long len = file.length();
    if (len < 12) throw new IOException("File is too small to be a font.");
    if (len > 48L * 1024 * 1024) throw new IOException("Font file exceeds 48 MB limit.");

    try (RandomAccessFile raf = new RandomAccessFile(file, "r")) {
      int sfnt = raf.readInt();
      String format;
      if (sfnt == 0x00010000 || sfnt == 0x74727565) { // 0x00010000 or 'true'
        format = "TTF";
      } else if (sfnt == 0x4F54544F) { // 'OTTO'
        format = "OTF";
      } else if (sfnt == 0x74746366) { // 'ttcf'
        throw new IOException("TrueType Collections (.ttc) are not supported. Pick a .ttf or .otf file.");
      } else {
        throw new IOException("Unsupported or corrupted font file (not TTF/OTF).");
      }

      int numTables = raf.readUnsignedShort();
      if (numTables == 0 || numTables > 128 || 12L + numTables * 16L > len) {
        throw new IOException("Malformed SFNT table directory.");
      }
      raf.skipBytes(6); // searchRange, entrySelector, rangeShift

      long cmapOff = -1, cmapLen = 0;
      long fvarOff = -1, fvarLen = 0;
      byte[] tagBuf = new byte[4];
      for (int i = 0; i < numTables; i++) {
        raf.readFully(tagBuf);
        String tag = new String(tagBuf, StandardCharsets.US_ASCII);
        raf.skipBytes(4); // checkSum
        long offset = raf.readInt() & 0xFFFFFFFFL;
        long tLen = raf.readInt() & 0xFFFFFFFFL;
        if (offset + tLen > len) continue;
        if ("cmap".equals(tag)) {
          cmapOff = offset;
          cmapLen = tLen;
        } else if ("fvar".equals(tag)) {
          fvarOff = offset;
          fvarLen = tLen;
        }
      }
      if (cmapOff < 0 || cmapLen < 4) {
        throw new IOException("Font has no valid cmap table.");
      }

      boolean[] axes = parseFvar(raf, fvarOff, fvarLen, len);
      boolean[] coverage = parseCmap(raf, cmapOff, cmapLen, len);
      return new Info(format, axes[0], axes[1], coverage[0], coverage[1], len);
    }
  }

  private static boolean[] parseFvar(RandomAccessFile raf, long off, long tLen, long fileLen)
      throws IOException {
    boolean hasWght = false, hasItal = false;
    if (off < 0 || tLen < 16 || off + tLen > fileLen) return new boolean[] {false, false};
    raf.seek(off);
    raf.skipBytes(4); // majorVersion, minorVersion
    int axesArrayOffset = raf.readUnsignedShort();
    raf.skipBytes(2); // reserved
    int axisCount = raf.readUnsignedShort();
    int axisSize = raf.readUnsignedShort();
    if (axisSize < 20 || axisCount > 64) return new boolean[] {false, false};
    byte[] tagBuf = new byte[4];
    for (int i = 0; i < axisCount; i++) {
      long pos = off + axesArrayOffset + (long) i * axisSize;
      if (pos + 20 > off + tLen) break;
      raf.seek(pos);
      raf.readFully(tagBuf);
      String axis = new String(tagBuf, StandardCharsets.US_ASCII);
      if ("wght".equals(axis)) hasWght = true;
      else if ("ital".equals(axis)) hasItal = true;
    }
    return new boolean[] {hasWght, hasItal};
  }

  private static boolean[] parseCmap(RandomAccessFile raf, long off, long tLen, long fileLen)
      throws IOException {
    if (off + tLen > fileLen) return new boolean[] {false, false};
    raf.seek(off);
    raf.skipBytes(2); // version
    int numSubtables = raf.readUnsignedShort();
    if (numSubtables > 64) numSubtables = 64;
    List<Long> subOffsets = new ArrayList<>();
    for (int i = 0; i < numSubtables; i++) {
      if (4L + (i + 1) * 8L > tLen) break;
      int platformId = raf.readUnsignedShort();
      int encodingId = raf.readUnsignedShort();
      long subOff = raf.readInt() & 0xFFFFFFFFL;
      // Unicode (platform 0) or Windows Unicode BMP/Full (platform 3, enc 1 or 10).
      if (platformId == 0 || (platformId == 3 && (encodingId == 1 || encodingId == 10))) {
        if (subOff < tLen) subOffsets.add(off + subOff);
      }
    }
    boolean hasKorean = false;
    boolean hasLatin = false;
    for (long subPos : subOffsets) {
      if (subPos + 4 > fileLen) continue;
      raf.seek(subPos);
      int fmt = raf.readUnsignedShort();
      if (fmt == 4) {
        boolean[] r = checkFormat4(raf, subPos, fileLen);
        hasKorean |= r[0];
        hasLatin |= r[1];
      } else if (fmt == 12) {
        boolean[] r = checkFormat12(raf, subPos, fileLen);
        hasKorean |= r[0];
        hasLatin |= r[1];
      }
      if (hasKorean && hasLatin) break;
    }
    return new boolean[] {hasKorean, hasLatin};
  }

  private static boolean[] checkFormat4(RandomAccessFile raf, long subPos, long fileLen)
      throws IOException {
    if (subPos + 14 > fileLen) return new boolean[] {false, false};
    raf.seek(subPos + 2);
    int length = raf.readUnsignedShort();
    if (length < 14 || subPos + length > fileLen) return new boolean[] {false, false};
    raf.skipBytes(2); // language
    int segCountX2 = raf.readUnsignedShort();
    int segCount = segCountX2 / 2;
    if (segCount <= 0 || 16L + segCount * 8L > length) return new boolean[] {false, false};
    raf.skipBytes(6); // searchRange, entrySelector, rangeShift
    int[] endCode = new int[segCount];
    for (int i = 0; i < segCount; i++) endCode[i] = raf.readUnsignedShort();
    raf.skipBytes(2); // reservedPad
    int[] startCode = new int[segCount];
    for (int i = 0; i < segCount; i++) startCode[i] = raf.readUnsignedShort();
    int[] idDelta = new int[segCount];
    for (int i = 0; i < segCount; i++) idDelta[i] = raf.readShort();
    long idRangeOffPos = raf.getFilePointer();
    int[] idRangeOffset = new int[segCount];
    for (int i = 0; i < segCount; i++) idRangeOffset[i] = raf.readUnsignedShort();

    boolean kr = true;
    for (int cp : HANGUL_SAMPLES) {
      if (!format4Has(raf, cp, segCount, startCode, endCode, idDelta, idRangeOffset, idRangeOffPos, subPos + length)) {
        kr = false;
        break;
      }
    }
    boolean lat = true;
    for (int cp : LATIN_SAMPLES) {
      if (!format4Has(raf, cp, segCount, startCode, endCode, idDelta, idRangeOffset, idRangeOffPos, subPos + length)) {
        lat = false;
        break;
      }
    }
    return new boolean[] {kr, lat};
  }

  private static boolean format4Has(
      RandomAccessFile raf,
      int cp,
      int segCount,
      int[] startCode,
      int[] endCode,
      int[] idDelta,
      int[] idRangeOffset,
      long idRangeOffPos,
      long subEnd)
      throws IOException {
    for (int i = 0; i < segCount; i++) {
      if (cp >= startCode[i] && cp <= endCode[i]) {
        if (idRangeOffset[i] == 0) {
          return ((cp + idDelta[i]) & 0xFFFF) != 0;
        }
        long glyphOff = idRangeOffPos + i * 2L + idRangeOffset[i] + (cp - startCode[i]) * 2L;
        if (glyphOff + 2 > subEnd) return false;
        raf.seek(glyphOff);
        int g = raf.readUnsignedShort();
        return g != 0 && ((g + idDelta[i]) & 0xFFFF) != 0;
      }
    }
    return false;
  }

  private static boolean[] checkFormat12(RandomAccessFile raf, long subPos, long fileLen)
      throws IOException {
    if (subPos + 16 > fileLen) return new boolean[] {false, false};
    raf.seek(subPos + 4);
    long length = raf.readInt() & 0xFFFFFFFFL;
    if (length < 16 || subPos + length > fileLen) return new boolean[] {false, false};
    raf.skipBytes(4); // language
    long numGroups = raf.readInt() & 0xFFFFFFFFL;
    if (numGroups > 200000 || 16L + numGroups * 12L > length) return new boolean[] {false, false};

    int krMask = 0, latMask = 0;
    for (long i = 0; i < numGroups; i++) {
      long start = raf.readInt() & 0xFFFFFFFFL;
      long end = raf.readInt() & 0xFFFFFFFFL;
      long startGlyph = raf.readInt() & 0xFFFFFFFFL;
      for (int k = 0; k < HANGUL_SAMPLES.length; k++) {
        int cp = HANGUL_SAMPLES[k];
        if (cp >= start && cp <= end && (startGlyph + (cp - start)) != 0) krMask |= (1 << k);
      }
      for (int k = 0; k < LATIN_SAMPLES.length; k++) {
        int cp = LATIN_SAMPLES[k];
        if (cp >= start && cp <= end && (startGlyph + (cp - start)) != 0) latMask |= (1 << k);
      }
      if (krMask == ((1 << HANGUL_SAMPLES.length) - 1)
          && latMask == ((1 << LATIN_SAMPLES.length) - 1)) break;
    }
    return new boolean[] {
      krMask == ((1 << HANGUL_SAMPLES.length) - 1),
      latMask == ((1 << LATIN_SAMPLES.length) - 1)
    };
  }

  /**
   * Patches a ColorOS/Android font XML ({@code font_fallback.xml}, {@code fonts.xml},
   * {@code fonts_base.xml}, {@code fonts_ule.xml}) for the chosen scope and font capabilities.
   *
   * <p>Preserves all non-target languages (Japanese, Chinese, emoji, serif fallbacks) untouched.
   */
  public static String patchFontXml(
      String xml,
      String scope,
      String koreanTargetFilename,
      boolean isFallbackXml,
      boolean hasWght,
      boolean hasItal) {
    checkScope(scope);
    if (xml == null || !xml.contains("<familyset") || !xml.contains("</familyset>")) {
      throw new IllegalArgumentException("Invalid Android font XML.");
    }
    String result = xml;

    // 1. Patch <family lang="ko"> for Korean replacement (removing index="1" from NotoSansCJK-Regular.ttc).
    if (SCOPE_ALL.equals(scope) || SCOPE_KOREAN.equals(scope)) {
      if (koreanTargetFilename == null || !koreanTargetFilename.matches("[A-Za-z0-9._-]+\\.ttf")) {
        throw new IllegalArgumentException("Invalid Korean target font filename.");
      }
      Pattern koPat =
          Pattern.compile("(<family\\s+lang=\"ko\"[^>]*>)(.*?)(</family>)", Pattern.DOTALL);
      Matcher m = koPat.matcher(result);
      StringBuffer sb = new StringBuffer();
      boolean foundKo = false;
      while (m.find()) {
        foundKo = true;
        String open = m.group(1);
        String body = m.group(2);
        String close = m.group(3);
        String patchedBody = patchKoreanFamilyBody(body, koreanTargetFilename, isFallbackXml, hasWght);
        m.appendReplacement(sb, Matcher.quoteReplacement(open + patchedBody + close));
      }
      m.appendTail(sb);
      if (!foundKo) throw new IllegalStateException("Could not find <family lang=\"ko\"> in font XML.");
      result = sb.toString();
    }

    // 2. Patch sans-serif / roboto / sans-serif-condensed variable axes when Latin is replaced by a
    //    static font (or a variable font without an ital axis).
    if ((SCOPE_ALL.equals(scope) || SCOPE_LATIN.equals(scope)) && (!hasWght || !hasItal)) {
      result = patchPrimarySansAxes(result, hasWght, hasItal);
    }

    if (!result.contains("<familyset") || !result.contains("</familyset>")) {
      throw new IllegalStateException("Patched font XML failed sanity check.");
    }
    validateFontXml(result);
    return result;
  }

  private static void validateFontXml(String xml) {
    if (xml.contains("<!DOCTYPE") || xml.contains("<!ENTITY")) {
      throw new IllegalStateException("Patched font XML contains disallowed DTD/entity.");
    }
    try {
      DocumentBuilderFactory f = DocumentBuilderFactory.newInstance();
      f.setExpandEntityReferences(false);
      Document doc =
          f.newDocumentBuilder()
              .parse(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)));
      if (doc.getDocumentElement() == null
          || !"familyset".equals(doc.getDocumentElement().getNodeName())) {
        throw new IllegalStateException("Patched font XML root element is not <familyset>.");
      }
    } catch (IllegalStateException e) {
      throw e;
    } catch (Exception e) {
      throw new IllegalStateException("Patched font XML is malformed: " + e.getMessage(), e);
    }
  }

  private static String patchKoreanFamilyBody(
      String body, String targetFile, boolean isFallbackXml, boolean hasWght) {
    // Preserve any fallbackFor="serif" font (NotoSerifCJK-Regular.ttc) untouched.
    StringBuilder preserved = new StringBuilder();
    Matcher fontTag = Pattern.compile("<font\\b[^>]*>.*?</font>", Pattern.DOTALL).matcher(body);
    while (fontTag.find()) {
      String entry = fontTag.group();
      if (entry.contains("fallbackFor=\"serif\"")) {
        preserved.append("\n    ").append(entry.trim());
      }
    }
    StringBuilder out = new StringBuilder();
    if (isFallbackXml) {
      if (hasWght) {
        out.append("\n    <font weight=\"400\" style=\"normal\" supportedAxes=\"wght\">")
            .append(targetFile)
            .append("</font>");
      } else {
        out.append("\n    <font weight=\"400\" style=\"normal\">")
            .append(targetFile)
            .append("</font>");
      }
    } else if (hasWght) {
      for (int w = 100; w <= 900; w += 100) {
        out.append("\n        <font weight=\"")
            .append(w)
            .append("\" style=\"normal\">")
            .append(targetFile)
            .append("\n            <axis tag=\"wght\" stylevalue=\"")
            .append(w)
            .append("\"/>\n        </font>");
      }
    } else {
      out.append("\n        <font weight=\"400\" style=\"normal\">")
          .append(targetFile)
          .append("</font>");
    }
    out.append(preserved).append("\n  ");
    return out.toString();
  }

  private static String patchPrimarySansAxes(String xml, boolean hasWght, boolean hasItal) {
    Pattern famPat =
        Pattern.compile(
            "(<family\\s+name=\"(?:sans-serif|roboto|sans-serif-condensed)\"[^>]*>)(.*?)(</family>)",
            Pattern.DOTALL);
    Pattern fontOpenPat = Pattern.compile("<font\\b([^>]*)>");
    Pattern hasWeightPat = Pattern.compile("\\bweight\\s*=");
    Pattern hasStylePat = Pattern.compile("\\bstyle\\s*=");
    Pattern supportedAxesPat = Pattern.compile("\\s*supportedAxes=\"([^\"]*)\"");
    Matcher m = famPat.matcher(xml);
    StringBuffer sb = new StringBuffer();
    while (m.find()) {
      String open = m.group(1);
      String body = m.group(2);
      String close = m.group(3);
      if (!hasWght) {
        // Static font: drop supportedAxes and axis children without duplicating existing
        // weight/style attributes on <font> tags.
        Matcher fm = fontOpenPat.matcher(body);
        StringBuffer fbuf = new StringBuffer();
        while (fm.find()) {
          String attrs = fm.group(1);
          if (supportedAxesPat.matcher(attrs).find()) {
            String stripped = supportedAxesPat.matcher(attrs).replaceAll("").trim();
            StringBuilder rebuilt = new StringBuilder();
            if (!stripped.isEmpty()) rebuilt.append(' ').append(stripped);
            if (!hasWeightPat.matcher(stripped).find()) rebuilt.append(" weight=\"400\"");
            if (!hasStylePat.matcher(stripped).find()) rebuilt.append(" style=\"normal\"");
            fm.appendReplacement(fbuf, Matcher.quoteReplacement("<font" + rebuilt + ">"));
          } else {
            fm.appendReplacement(fbuf, Matcher.quoteReplacement(fm.group(0)));
          }
        }
        fm.appendTail(fbuf);
        body = fbuf.toString();
        body = body.replaceAll("<axis\\s+tag=\"(?:wght|ital|wdth)\"[^>]*/>", "");
      } else if (!hasItal) {
        body = body.replace("supportedAxes=\"wght,ital\"", "supportedAxes=\"wght\"");
        body = body.replace("supportedAxes=\"ital,wght\"", "supportedAxes=\"wght\"");
        body = body.replaceAll("<axis\\s+tag=\"ital\"[^>]*/>", "");
      }
      m.appendReplacement(sb, Matcher.quoteReplacement(open + body + close));
    }
    m.appendTail(sb);
    return sb.toString();
  }
}
