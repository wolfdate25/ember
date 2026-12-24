// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.updates;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import dev.mokomis.oppopilot.core.*;
import java.io.*;
import java.net.URL;
import java.security.MessageDigest;
import javax.net.ssl.HttpsURLConnection;

/**
 * In-app updater backend: checks the project's GitHub latest release, caches the result, and — only
 * after verifying the downloaded APK's SHA-256 and that it is signed by the same certificate as the
 * running app — installs it in place with root. Source is hard-locked to {@link AppUpdate#REPO}; no
 * URL is taken from anywhere but that release's own GitHub assets. Used by the Updates page and by
 * the dashboard's dismissible "update available" banner.
 */
public final class AppUpdater {
  private AppUpdater() {}

  private static final int MAX = 64 * 1024 * 1024;
  private static final long CHECK_INTERVAL_MS = 24 * 60 * 60 * 1000L;
  private static final String PREFS = "app_updates";

  public static String installedVersion(Context c) {
    try {
      return c.getPackageManager().getPackageInfo(c.getPackageName(), 0).versionName;
    } catch (Exception e) {
      return "unknown";
    }
  }

  private static SharedPreferences prefs(Context c) {
    return c.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
  }

  // ---- Network check + cache ----

  /** GETs and parses the latest release. Network; call off the UI thread. */
  public static AppUpdate.Release fetchLatest() throws Exception {
    byte[] body = httpGet(AppUpdate.LATEST_API, "application/vnd.github+json", false);
    return AppUpdate.parse(new String(body, java.nio.charset.StandardCharsets.UTF_8));
  }

  /** Fetches and caches the latest release; returns it (or null). Network. */
  public static AppUpdate.Release refresh(Context c) throws Exception {
    AppUpdate.Release r = fetchLatest();
    if (r != null) {
      prefs(c)
          .edit()
          .putString("version", r.versionName)
          .putString("notes", r.notes)
          .putString("apkUrl", r.apkUrl)
          .putString("shaUrl", r.shaUrl == null ? "" : r.shaUrl)
          .putString("apkName", r.apkName)
          .putString("tag", r.tag)
          .putLong("checkedAt", System.currentTimeMillis())
          .apply();
    }
    return r;
  }

  /** Refreshes the cache at most once a day. Best-effort; swallows offline/other errors. */
  public static void maybeRefresh(Context c) {
    if (System.currentTimeMillis() - prefs(c).getLong("checkedAt", 0) < CHECK_INTERVAL_MS) return;
    try {
      refresh(c);
    } catch (Exception ignored) {
      // offline or rate-limited; keep whatever is cached.
    }
  }

  /** The cached release, or null if nothing has been fetched. No network. */
  public static AppUpdate.Release cached(Context c) {
    SharedPreferences p = prefs(c);
    String v = p.getString("version", null), apkUrl = p.getString("apkUrl", null);
    if (v == null || apkUrl == null || !apkUrl.contains("/" + AppUpdate.REPO + "/")) return null;
    String sha = p.getString("shaUrl", "");
    return new AppUpdate.Release(
        p.getString("tag", "v" + v), v, p.getString("notes", ""), apkUrl, sha.isEmpty() ? null : sha,
        p.getString("apkName", "Ember-" + v + ".apk"));
  }

  /** The cached release if it's newer than installed and not dismissed; else null. No network. */
  public static AppUpdate.Release availableUpdate(Context c) {
    AppUpdate.Release r = cached(c);
    if (r == null || !AppUpdate.isNewer(installedVersion(c), r.versionName)) return null;
    return r.versionName.equals(prefs(c).getString("dismissed", "")) ? null : r;
  }

  public static void dismiss(Context c, String version) {
    prefs(c).edit().putString("dismissed", version).apply();
  }

  // ---- Download, verify, install ----

  /**
   * Downloads the release APK, verifies checksum and signer, then root-installs it in place. Every
   * failure path stops before installing. Returns a short status.
   */
  public static String downloadAndInstall(Context c, RootExecutor root, AppUpdate.Release r) throws Exception {
    if (!AppUpdate.isGithubDownload(r.apkUrl)) throw new IOException("Update URL isn't a GitHub asset.");
    if (r.shaUrl == null || !AppUpdate.isGithubDownload(r.shaUrl))
      throw new IOException("Release has no verified GitHub SHA-256 checksum — refused.");
    if (!AppUpdate.isNewer(installedVersion(c), r.versionName))
      throw new IOException("Already on " + installedVersion(c) + ".");

    byte[] apk = httpGet(r.apkUrl, null, true);

    String published =
        AppUpdate.parseSha256(
            new String(httpGet(r.shaUrl, null, true), java.nio.charset.StandardCharsets.UTF_8));
    if (published == null)
      throw new IOException("Invalid SHA-256 checksum file — download rejected.");
    if (!published.equals(sha256(apk)))
      throw new IOException("Checksum mismatch — download rejected.");

    File file = new File(c.getCacheDir(), "ember-update.apk");
    try (FileOutputStream out = new FileOutputStream(file)) {
      out.write(apk);
    }
    try {
      if (!signerMatches(c, file.getAbsolutePath()))
        throw new IOException("The downloaded APK isn't signed by Ember's key — refused.");
      String tmp = "/data/local/tmp/ember-update.apk";
      String out =
          root.run(
              Shell.guard()
                  + "trap '' PIPE\n"
                  + "TMP=" + tmp + "\n"
                  + "trap 'rm -f \"$TMP\" 2>/dev/null || true' EXIT\n"
                  + "cp " + Shell.quote(file.getAbsolutePath()) + " \"$TMP\""
                  + " || fail 'Could not stage the update.'\n"
                  + "chmod 644 \"$TMP\"\n"
                  + "R=$(pm install -r \"$TMP\" 2>&1) || true\n"
                  + "rm -f \"$TMP\" 2>/dev/null || true\n"
                  + "case \"$R\" in *Success*)"
                  + " setsid sh -c 'sleep 1; am start -n dev.mokomis.oppopilot/.MainActivity"
                  + " </dev/null >/dev/null 2>&1' </dev/null >/dev/null 2>&1 & echo ok ;;"
                  + " *) fail \"Install failed: $R\" ;; esac\n",
              120);
      return out.contains("ok") ? "Updated to " + r.versionName + ". Ember will reopen." : out;
    } finally {
      file.delete();
    }
  }

  /** True if the APK at {@code path} is signed by the same certificate as the installed app. */
  static boolean signerMatches(Context c, String path) {
    try {
      PackageManager pm = c.getPackageManager();
      int flag = PackageManager.GET_SIGNING_CERTIFICATES;
      String installed = firstSignerSha(pm.getPackageInfo(c.getPackageName(), flag).signingInfo.getApkContentsSigners());
      PackageInfo archive = pm.getPackageArchiveInfo(path, flag);
      if (archive == null || archive.signingInfo == null) return false;
      if (!c.getPackageName().equals(archive.packageName)) return false;
      String incoming = firstSignerSha(archive.signingInfo.getApkContentsSigners());
      return installed != null && installed.equals(incoming);
    } catch (Exception e) {
      return false;
    }
  }

  private static String firstSignerSha(Signature[] sigs) throws Exception {
    return sigs == null || sigs.length == 0 ? null : sha256(sigs[0].toByteArray());
  }

  // ---- HTTPS GET: GitHub only (including every redirect hop), size-capped ----

  static byte[] httpGet(String url, String accept, boolean assetOnly) throws Exception {
    int redirects = 0;
    while (true) {
      if (!AppUpdate.isAllowedUpdateUrl(url, assetOnly))
        throw new IOException("Refusing non-GitHub URL.");
      HttpsURLConnection conn = (HttpsURLConnection) new URL(url).openConnection();
      conn.setInstanceFollowRedirects(false);
      conn.setConnectTimeout(30000);
      conn.setReadTimeout(60000);
      conn.setRequestProperty("User-Agent", "Ember-Updater");
      if (accept != null) conn.setRequestProperty("Accept", accept);
      try {
        int code = conn.getResponseCode();
        if (code >= 300 && code < 400) {
          String loc = conn.getHeaderField("Location");
          if (loc == null || ++redirects > 5) throw new IOException("Too many redirects.");
          url = new URL(new URL(url), loc).toString();
          continue;
        }
        if (code != 200) throw new IOException("GitHub returned HTTP " + code + ".");
        try (InputStream in = conn.getInputStream()) {
          ByteArrayOutputStream bytes = new ByteArrayOutputStream();
          byte[] chunk = new byte[16384];
          int n;
          while ((n = in.read(chunk)) != -1) {
            if (bytes.size() + n > MAX) throw new IOException("Download exceeded the size limit.");
            bytes.write(chunk, 0, n);
          }
          return bytes.toByteArray();
        }
      } finally {
        conn.disconnect();
      }
    }
  }

  static String sha256(byte[] bytes) throws Exception {
    StringBuilder s = new StringBuilder();
    for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes)) s.append(String.format("%02x", b & 0xFF));
    return s.toString();
  }
}
