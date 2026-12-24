// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.core;

import java.util.regex.*;

/**
 * Pure logic for the in-app updater: the fixed update source, parsing a GitHub "latest release"
 * response, and comparing versions. No Android or network types, so it is covered by JVM tests.
 * The download, checksum/signature verification and install live in the feature (they need Android).
 */
public final class AppUpdate {
  private AppUpdate() {}

  /** The one repository updates ever come from. Not user-configurable, by design. */
  public static final String REPO = "wolfdate25/ember";
  public static final String LATEST_API =
      "https://api.github.com/repos/" + REPO + "/releases/latest";

  /** What a published release offers us. */
  public static final class Release {
    public final String tag, versionName, notes, apkUrl, shaUrl, apkName;

    public Release(String tag, String versionName, String notes, String apkUrl, String shaUrl, String apkName) {
      this.tag = tag;
      this.versionName = versionName;
      this.notes = notes;
      this.apkUrl = apkUrl;
      this.shaUrl = shaUrl;
      this.apkName = apkName;
    }
  }

  /**
   * Parses the GitHub releases/latest JSON. Returns null if it isn't a usable release (no tag or no
   * Ember APK asset). Only the download URLs are trusted from here; they must point at github.com.
   */
  public static Release parse(String json) {
    if (json == null) return null;
    String tag = group(json, "\"tag_name\"\\s*:\\s*\"([^\"]+)\"");
    if (tag == null) return null;
    String apkUrl = null, shaUrl = null;
    Matcher m =
        Pattern.compile("\"browser_download_url\"\\s*:\\s*\"(https://[^\"]+?)\"").matcher(json);
    while (m.find()) {
      String url = m.group(1);
      if (!isGithubDownload(url)) continue;
      if (url.endsWith(".apk.sha256") && shaUrl == null) shaUrl = url;
      else if (url.endsWith(".apk") && apkUrl == null) apkUrl = url;
    }
    if (apkUrl == null) return null;
    String apkName = apkUrl.substring(apkUrl.lastIndexOf('/') + 1);
    String version = tag.startsWith("v") ? tag.substring(1) : tag;
    return new Release(tag, version, notes(json), apkUrl, shaUrl, apkName);
  }

  /** Only accept asset URLs served from GitHub, so a crafted JSON can't point the installer elsewhere. */
  public static boolean isGithubDownload(String url) {
    if (url == null) return false;
    return url.startsWith("https://github.com/")
        || url.startsWith("https://objects.githubusercontent.com/")
        || url.startsWith("https://release-assets.githubusercontent.com/");
  }

  /** Host allowlist checked on every request and redirect hop. */
  public static boolean isAllowedUpdateUrl(String url, boolean assetOnly) {
    if (url == null) return false;
    if (assetOnly) return isGithubDownload(url);
    return url.startsWith("https://api.github.com/") || isGithubDownload(url);
  }

  /** Extracts a validated 64-hex SHA-256 digest from a {@code .sha256} file body, or null. */
  public static String parseSha256(String text) {
    if (text == null) return null;
    String trimmed = text.trim();
    if (trimmed.isEmpty()) return null;
    String token = trimmed.split("\\s+")[0].toLowerCase(java.util.Locale.ROOT);
    return token.matches("[0-9a-f]{64}") ? token : null;
  }

  /**
   * Release notes (JSON "body"), decoded iteratively without recursive regex backtracking so long
   * release notes never trigger {@link StackOverflowError}. Empty when absent.
   */
  private static String notes(String json) {
    Matcher key = Pattern.compile("\"body\"\\s*:\\s*\"").matcher(json);
    if (!key.find()) return "";
    StringBuilder out = new StringBuilder();
    for (int i = key.end(); i < json.length(); i++) {
      char c = json.charAt(i);
      if (c == '"') break;
      if (c != '\\' || i + 1 >= json.length()) {
        out.append(c);
        continue;
      }
      char n = json.charAt(++i);
      switch (n) {
        case 'n': out.append('\n'); break;
        case 'r': break;
        case 't': out.append('\t'); break;
        case 'u':
          if (i + 4 < json.length()) {
            try {
              out.append((char) Integer.parseInt(json.substring(i + 1, i + 5), 16));
              i += 4;
            } catch (NumberFormatException e) {
              out.append(n);
            }
          }
          break;
        default: out.append(n); // ", \, /
      }
    }
    return out.toString().trim();
  }

  /** Whether {@code latest} is a strictly higher version than {@code current}. */
  public static boolean isNewer(String current, String latest) {
    return compare(current, latest) < 0;
  }

  /**
   * Compares dotted numeric versions ("1.2.3"). Missing trailing parts count as 0, so 1.2 == 1.2.0.
   * Non-numeric suffixes on a part are ignored ("1.2.3-cos17" → 1,2,3). Null/blank sorts lowest.
   */
  public static int compare(String a, String b) {
    int[] pa = parts(a), pb = parts(b);
    int n = Math.max(pa.length, pb.length);
    for (int i = 0; i < n; i++) {
      int x = i < pa.length ? pa[i] : 0, y = i < pb.length ? pb[i] : 0;
      if (x != y) return Integer.compare(x, y);
    }
    return 0;
  }

  private static int[] parts(String v) {
    if (v == null) return new int[] {0};
    v = v.trim();
    if (v.startsWith("v")) v = v.substring(1);
    if (v.isEmpty()) return new int[] {0};
    String[] raw = v.split("\\.");
    int[] out = new int[raw.length];
    for (int i = 0; i < raw.length; i++) {
      Matcher m = Pattern.compile("^(\\d+)").matcher(raw[i]);
      out[i] = m.find() ? Integer.parseInt(m.group(1)) : 0;
    }
    return out;
  }

  private static String group(String s, String regex) {
    Matcher m = Pattern.compile(regex).matcher(s);
    return m.find() ? m.group(1) : null;
  }
}
