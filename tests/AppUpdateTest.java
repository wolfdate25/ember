package dev.mokomis.oppopilot.tests;

import dev.mokomis.oppopilot.core.AppUpdate;

/** Version comparison, GitHub release parsing, and the asset-URL allowlist for the in-app updater. */
public final class AppUpdateTest {
  static void check(boolean v, String what) {
    if (!v) throw new AssertionError(what);
  }

  public static void main(String[] args) {
    // Version compare: numeric, dotted, padded, suffix-tolerant.
    check(AppUpdate.isNewer("1.2.3", "1.2.4"), "patch bump newer");
    check(AppUpdate.isNewer("1.2.3", "1.3.0"), "minor bump newer");
    check(!AppUpdate.isNewer("1.2.3", "1.2.3"), "same is not newer");
    check(!AppUpdate.isNewer("1.2.3", "1.2.2"), "older is not newer");
    check(!AppUpdate.isNewer("1.2.10", "1.2.9"), "numeric not lexical (10 > 9)");
    check(AppUpdate.isNewer("1.2.9", "1.2.10"), "numeric not lexical (10 > 9) reverse");
    check(AppUpdate.compare("1.2", "1.2.0") == 0, "missing parts are zero");
    check(!AppUpdate.isNewer("1.2.3", "1.2.3-cos17"), "suffix ignored, equal");
    check(AppUpdate.isNewer("v1.2.3", "v1.2.4"), "leading v tolerated");

    // Locked update repository.
    check(AppUpdate.REPO.equals("wolfdate25/ember"), "repo locked to wolfdate25/ember");
    check(
        AppUpdate.LATEST_API.equals("https://api.github.com/repos/wolfdate25/ember/releases/latest"),
        "latest api matches fork repo");

    // Asset-URL allowlist: only GitHub hosts (and strict on redirects).
    check(AppUpdate.isGithubDownload("https://github.com/wolfdate25/ember/releases/download/v1.2.8/Ember-1.2.8.apk"), "github.com ok");
    check(AppUpdate.isGithubDownload("https://objects.githubusercontent.com/x/y"), "objects host ok");
    check(!AppUpdate.isGithubDownload("https://evil.example.com/Ember-9.9.9.apk"), "foreign host rejected");
    check(!AppUpdate.isGithubDownload("https://github.com.evil.example.com/x.apk"), "lookalike host rejected");
    check(!AppUpdate.isGithubDownload("http://github.com/x.apk"), "non-https rejected");
    check(!AppUpdate.isGithubDownload(null), "null url rejected");
    check(AppUpdate.isAllowedUpdateUrl(AppUpdate.LATEST_API, false), "api host ok for metadata");
    check(!AppUpdate.isAllowedUpdateUrl(AppUpdate.LATEST_API, true), "api host rejected for asset download");
    check(!AppUpdate.isAllowedUpdateUrl("https://evil.example.com/redirect", false), "foreign redirect rejected");

    // SHA-256 parsing: must be an exact 64-hex digest, never silently empty.
    String validHex = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";
    check(validHex.equals(AppUpdate.parseSha256(validHex + "  Ember-1.4.2.apk\n")), "sha256sum line parsed");
    check(validHex.equals(AppUpdate.parseSha256(validHex.toUpperCase(java.util.Locale.ROOT))), "uppercase sha256 normalized");
    check(AppUpdate.parseSha256("") == null, "empty sha rejected");
    check(AppUpdate.parseSha256("   \n") == null, "blank sha rejected");
    check(AppUpdate.parseSha256("not-a-hash") == null, "malformed sha rejected");
    check(AppUpdate.parseSha256(validHex.substring(0, 63)) == null, "short sha rejected");
    check(AppUpdate.parseSha256(null) == null, "null sha rejected");

    // Parse a realistic (trimmed) GitHub releases/latest payload.
    String json =
        "{\"tag_name\":\"v1.2.3\",\"name\":\"Ember 1.2.3\",\"body\":\"Line one\\nLine two \\\"q\\\"\","
            + "\"assets\":["
            + "{\"name\":\"Ember-1.2.3.apk\",\"browser_download_url\":\"https://github.com/wolfdate25/ember/releases/download/v1.2.3/Ember-1.2.3.apk\"},"
            + "{\"name\":\"Ember-1.2.3.apk.sha256\",\"browser_download_url\":\"https://github.com/wolfdate25/ember/releases/download/v1.2.3/Ember-1.2.3.apk.sha256\"}"
            + "]}";
    AppUpdate.Release r = AppUpdate.parse(json);
    check(r != null, "parsed");
    check(r.tag.equals("v1.2.3") && r.versionName.equals("1.2.3"), "tag/version: " + r.tag + "/" + r.versionName);
    check(r.apkName.equals("Ember-1.2.3.apk"), "apk name: " + r.apkName);
    check(r.apkUrl.endsWith("/Ember-1.2.3.apk") && !r.apkUrl.endsWith(".sha256"), "apk url: " + r.apkUrl);
    check(r.shaUrl != null && r.shaUrl.endsWith(".apk.sha256"), "sha url: " + r.shaUrl);
    check(r.notes.equals("Line one\nLine two \"q\""), "notes decoded: [" + r.notes + "]");
    check(AppUpdate.isNewer("1.2.2", r.versionName), "release is newer than 1.2.2");

    // A release that points its APK at a non-GitHub host yields no usable apkUrl.
    String evil =
        "{\"tag_name\":\"v9.9.9\",\"assets\":[{\"name\":\"Ember-9.9.9.apk\",\"browser_download_url\":\"https://evil.example.com/Ember-9.9.9.apk\"}]}";
    check(AppUpdate.parse(evil) == null, "foreign-hosted apk gives no release");

    // Long release notes (>10 KB with escapes) must not throw StackOverflowError.
    String longBody = "Line with \\\"quotes\\\" and 한글\\n".repeat(400);
    String longJson =
        "{\"tag_name\":\"v1.4.5\",\"body\":\""
            + longBody
            + "\",\"assets\":[{\"name\":\"Ember-1.4.5.apk\",\"browser_download_url\":\"https://github.com/wolfdate25/ember/releases/download/v1.4.5/Ember-1.4.5.apk\"}]}";
    AppUpdate.Release longRel = AppUpdate.parse(longJson);
    check(longRel != null && longRel.notes.contains("Line with \"quotes\" and 한글"), "long body parsed without StackOverflowError");

    // No tag, or no apk asset → null.
    check(AppUpdate.parse("{\"name\":\"x\"}") == null, "no tag → null");
    check(AppUpdate.parse("{\"tag_name\":\"v1.0\",\"assets\":[]}") == null, "no apk asset → null");

    System.out.println("PASS: app-update version compare, release parsing and host allowlist");
  }
}
