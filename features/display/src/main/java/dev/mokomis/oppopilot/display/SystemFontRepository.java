// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.display;

import dev.mokomis.oppopilot.core.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Manages system font bind mounts on ColorOS 17 (OPD2515) for both temporary and permanent root.
 *
 * <p>Never modifies /system or /system_ext. Staged font and patched XML files live under
 * {@code /data/adb/oppopilot/fonts/} and are bind-mounted via {@code font.sh}. On temporary root,
 * a cold reboot always returns to stock fonts. On permanent root, optional cold-boot persistence
 * installs a {@code post-fs-data.d} hook guarded by a {@code boot-pending} tripwire cleared once
 * {@code sys.boot_completed=1}.
 */
public final class SystemFontRepository {
  static final String DIR = "/data/adb/oppopilot/fonts";
  static final String ASSET = "oppopilot/display/font.sh";

  static final String[] XML_TARGETS = {
    "/system/etc/font_fallback.xml",
    "/system/etc/fonts.xml",
    "/system_ext/etc/fonts_base.xml",
    "/system_ext/etc/fonts_ule.xml",
  };

  static final String[] LATIN_FONT_TARGETS = {
    "/system/fonts/Roboto-Regular.ttf",
    "/system/fonts/RobotoStatic-Regular.ttf",
    "/system/fonts/SysSans-En-Regular.ttf",
  };

  static final String KOREAN_ONLY_FONT_TARGET = "/system/fonts/OplusOSUI-XThin.ttf";

  private final RootExecutor root;
  private final AssetSource assets;

  public SystemFontRepository(RootExecutor root, AssetSource assets) {
    this.root = root;
    this.assets = assets;
  }

  public static final class Status {
    public final int activeMountCount;
    public final List<String> mountedTargets;
    public final String savedName;
    public final String savedScope;
    public final String savedSummary;
    public final boolean hasSavedFont;
    public final boolean bootEnabled;
    public final boolean bootPending;
    public final String lastStatus;

    Status(
        int activeMountCount,
        List<String> mountedTargets,
        String savedName,
        String savedScope,
        String savedSummary,
        boolean hasSavedFont,
        boolean bootEnabled,
        boolean bootPending,
        String lastStatus) {
      this.activeMountCount = activeMountCount;
      this.mountedTargets = mountedTargets;
      this.savedName = savedName;
      this.savedScope = savedScope;
      this.savedSummary = savedSummary;
      this.hasSavedFont = hasSavedFont;
      this.bootEnabled = bootEnabled;
      this.bootPending = bootPending;
      this.lastStatus = lastStatus;
    }

    public boolean mounted() {
      return activeMountCount > 0;
    }
  }

  public Status read() throws Exception {
    return parse(
        root.run(
            Shell.guard()
                + "echo @@mounts\n"
                + "for t in"
                + " /system/fonts/Roboto-Regular.ttf"
                + " /system/fonts/RobotoStatic-Regular.ttf"
                + " /system/fonts/SysSans-En-Regular.ttf"
                + " /system/fonts/OplusOSUI-XThin.ttf"
                + " /system/etc/font_fallback.xml"
                + " /system/etc/fonts.xml"
                + " /system_ext/etc/fonts_base.xml"
                + " /system_ext/etc/fonts_ule.xml; do\n"
                + " grep -q \" $t \" /proc/1/mounts 2>/dev/null && echo \"$t\" || true\n"
                + "done\n"
                + "echo @@saved\n"
                + "[ -f "
                + DIR
                + "/custom.ttf ] && [ -f "
                + DIR
                + "/mounts.list ] && echo yes || echo no\n"
                + "echo @@boot\n"
                + "if [ -f "
                + DIR
                + "/boot-enabled ] || { [ -f /data/adb/post-fs-data.d/oppopilot_fonts.sh ] &&"
                + " head -n 3 /data/adb/post-fs-data.d/oppopilot_fonts.sh | grep -qF '# Ember:"
                + " system font'; }; then echo yes; else echo no; fi\n"
                + "echo @@pending\n"
                + "[ -f "
                + DIR
                + "/boot-pending ] && echo yes || echo no\n"
                + "echo @@meta\n"
                + "[ -f "
                + DIR
                + "/meta ] && cat "
                + DIR
                + "/meta || true\n"
                + "echo @@status\n"
                + "[ -f "
                + DIR
                + "/status ] && cat "
                + DIR
                + "/status || true\n"));
  }

  static Status parse(String out) {
    Map<String, List<String>> s = sections(out);
    List<String> mounts = s.getOrDefault("mounts", Collections.emptyList());
    boolean saved = "yes".equals(first(s, "saved", "no"));
    boolean bootEnabled = "yes".equals(first(s, "boot", "no"));
    boolean bootPending = "yes".equals(first(s, "pending", "no"));
    String name = "", scope = FontInspector.SCOPE_ALL, summary = "";
    for (String line : s.getOrDefault("meta", Collections.emptyList())) {
      int eq = line.indexOf('=');
      if (eq <= 0) continue;
      String k = line.substring(0, eq).trim();
      String v = line.substring(eq + 1).trim();
      if ("name".equals(k)) name = v;
      else if ("scope".equals(k) && FontInspector.validScope(v)) scope = v;
      else if ("summary".equals(k)) summary = v;
    }
    String status = first(s, "status", "");
    return new Status(
        mounts.size(), mounts, name, scope, summary, saved, bootEnabled, bootPending, status);
  }

  /**
   * Validates the chosen font file against {@code scope}, stages the font and patched stock XMLs
   * under {@code /data/adb/oppopilot/fonts}, and runs {@code font.sh apply}.
   */
  public String apply(File localFont, String displayName, FontInspector.Info info, String scope)
      throws Exception {
    FontInspector.checkCompatibility(info, scope);
    if (localFont == null || !localFont.isFile())
      throw new IllegalArgumentException("Font file is missing.");
    String cleanName = sanitizeDisplayName(displayName);
    String scriptAsset = readAsset(ASSET);

    // 1. Deploy font.sh and remove any earlier bind mounts so stock XMLs are read cleanly.
    StringBuilder prep =
        new StringBuilder(Shell.guard())
            .append(Shell.lock("font"))
            .append("mkdir -p ")
            .append(DIR)
            .append("/xml\nchmod 700 ")
            .append(DIR)
            .append("\n")
            .append(writeHereDoc(DIR + "/font.sh", scriptAsset))
            .append("chmod 700 ")
            .append(DIR)
            .append("/font.sh\n")
            .append("sh ")
            .append(DIR)
            .append("/font.sh restore >/dev/null\n")
            .append("cp ")
            .append(Shell.quote(localFont.getAbsolutePath()))
            .append(" ")
            .append(DIR)
            .append("/custom.ttf.new\n")
            .append("chmod 644 ")
            .append(DIR)
            .append("/custom.ttf.new\n")
            .append("mv -f ")
            .append(DIR)
            .append("/custom.ttf.new ")
            .append(DIR)
            .append("/custom.ttf\n");
    for (String xmlPath : XML_TARGETS) {
      String key = xmlKey(xmlPath);
      prep.append("if /system/bin/nsenter -t 1 -m -- test -f ")
          .append(xmlPath)
          .append("; then echo '@@xml:")
          .append(key)
          .append("'; /system/bin/nsenter -t 1 -m -- cat ")
          .append(xmlPath)
          .append("; echo ''; fi\n");
    }
    String stockDump = root.run(prep.toString(), 60);

    // 2. Patch each present stock XML in Java and build mounts.list.
    Map<String, String> stockXmls = parseXmlDump(stockDump);
    StringBuilder mountsList = new StringBuilder();
    if (FontInspector.SCOPE_ALL.equals(scope) || FontInspector.SCOPE_LATIN.equals(scope)) {
      for (String target : LATIN_FONT_TARGETS) {
        mountsList.append(DIR).append("/custom.ttf|").append(target).append('\n');
      }
    } else if (FontInspector.SCOPE_KOREAN.equals(scope)) {
      mountsList.append(DIR).append("/custom.ttf|").append(KOREAN_ONLY_FONT_TARGET).append('\n');
    }

    String koreanFile =
        FontInspector.SCOPE_KOREAN.equals(scope) ? "OplusOSUI-XThin.ttf" : "SysSans-En-Regular.ttf";

    StringBuilder stage = new StringBuilder(Shell.guard()).append(Shell.lock("font"));
    for (String xmlPath : XML_TARGETS) {
      String key = xmlKey(xmlPath);
      String raw = stockXmls.get(key);
      if (raw == null || raw.trim().isEmpty()) continue;
      boolean isFallback = xmlPath.endsWith("font_fallback.xml");
      String patched =
          FontInspector.patchFontXml(
              raw, scope, koreanFile, isFallback, info.hasWghtAxis, info.hasItalAxis);
      String stagedPath = DIR + "/xml/" + key;
      stage.append(writeHereDoc(stagedPath + ".new", patched))
          .append("mv -f ")
          .append(stagedPath)
          .append(".new ")
          .append(stagedPath)
          .append("\n");
      mountsList.append(stagedPath).append('|').append(xmlPath).append('\n');
    }

    String meta =
        "name="
            + cleanName
            + "\nscope="
            + scope
            + "\nsummary="
            + info.summary()
            + "\n";
    stage
        .append(writeHereDoc(DIR + "/mounts.list.new", mountsList.toString()))
        .append("mv -f ")
        .append(DIR)
        .append("/mounts.list.new ")
        .append(DIR)
        .append("/mounts.list\n")
        .append(writeHereDoc(DIR + "/meta.new", meta))
        .append("mv -f ")
        .append(DIR)
        .append("/meta.new ")
        .append(DIR)
        .append("/meta\n")
        .append("sh ")
        .append(DIR)
        .append("/font.sh apply\n");

    root.run(stage.toString(), 60);
    return "Font staged and mounted ("
        + cleanName
        + ", "
        + FontInspector.scopeLabel(scope)
        + "). Soft reboot to apply.";
  }

  /** Re-applies the previously saved font after a cold reboot + re-root. */
  public String reapplySaved() throws Exception {
    String scriptAsset = readAsset(ASSET);
    root.run(
        Shell.guard()
            + Shell.lock("font")
            + "[ -f "
            + DIR
            + "/custom.ttf ] && [ -f "
            + DIR
            + "/mounts.list ] || fail 'No saved font found.'\n"
            + writeHereDoc(DIR + "/font.sh", scriptAsset)
            + "chmod 700 "
            + DIR
            + "/font.sh\n"
            + "sh "
            + DIR
            + "/font.sh apply\n",
        60);
    return "Saved font re-mounted. Soft reboot to apply.";
  }

  /** Enables or disables opt-in cold-boot auto-apply (permanent root; guarded by boot-pending). */
  public String setBootPersistence(boolean enabled) throws Exception {
    String scriptAsset = readAsset(ASSET);
    String cmd = enabled ? "boot-enable" : "boot-disable";
    String verify =
        enabled
            ? "[ -f "
                + DIR
                + "/boot-enabled ] && [ -f /data/adb/post-fs-data.d/oppopilot_fonts.sh ] && [ -f"
                + " /data/adb/service.d/oppopilot_fonts.sh ] || fail 'Could not enable cold-boot"
                + " auto-apply.'\n"
            : "[ ! -f "
                + DIR
                + "/boot-enabled ] && [ ! -f /data/adb/post-fs-data.d/oppopilot_fonts.sh ] && ["
                + " ! -f /data/adb/service.d/oppopilot_fonts.sh ] || fail 'Could not disable"
                + " cold-boot auto-apply.'\n";
    root.run(
        Shell.guard()
            + Shell.lock("font")
            + "mkdir -p "
            + DIR
            + "\n"
            + writeHereDoc(DIR + "/font.sh", scriptAsset)
            + "chmod 700 "
            + DIR
            + "/font.sh\n"
            + "sh "
            + DIR
            + "/font.sh "
            + cmd
            + "\n"
            + verify,
        60);
    return enabled
        ? "Cold-boot auto-apply enabled (for permanent root, with boot-loop protection)."
        : "Cold-boot auto-apply disabled. Cold reboots will boot with stock fonts.";
  }

  /** Unmounts all font bind mounts (and optionally removes the saved font copy). */
  public String restore(boolean deleteSaved) throws Exception {
    String scriptAsset = readAsset(ASSET);
    StringBuilder script =
        new StringBuilder(Shell.guard())
            .append(Shell.lock("font"))
            .append("mkdir -p ")
            .append(DIR)
            .append("\n")
            .append(writeHereDoc(DIR + "/font.sh", scriptAsset))
            .append("chmod 700 ")
            .append(DIR)
            .append("/font.sh\n")
            .append("sh ")
            .append(DIR)
            .append("/font.sh restore\n");
    if (deleteSaved) {
      script.append("rm -rf ").append(DIR).append("/xml ").append(DIR).append("/custom.ttf ")
          .append(DIR).append("/mounts.list ").append(DIR).append("/meta\n");
    }
    root.run(script.toString(), 60);
    return deleteSaved
        ? "Stock fonts restored and saved font cleared. Soft reboot to apply."
        : "Stock fonts restored (saved font kept for re-apply). Soft reboot to apply.";
  }

  static String sanitizeDisplayName(String raw) {
    if (raw == null || raw.trim().isEmpty()) return "custom.ttf";
    String s = raw.trim().replaceAll("[\\r\\n=]", " ");
    return s.length() > 80 ? s.substring(0, 80) : s;
  }

  private static String xmlKey(String path) {
    return path.substring(path.lastIndexOf('/') + 1);
  }

  private static Map<String, String> parseXmlDump(String dump) {
    Map<String, String> out = new LinkedHashMap<>();
    String current = null;
    StringBuilder buf = new StringBuilder();
    for (String line : dump.split("\n", -1)) {
      if (line.startsWith("@@xml:")) {
        if (current != null) out.put(current, buf.toString());
        current = line.substring(6).trim();
        buf.setLength(0);
      } else if (current != null) {
        buf.append(line).append('\n');
      }
    }
    if (current != null) out.put(current, buf.toString());
    return out;
  }

  private static String writeHereDoc(String path, String content) {
    String marker = "EMBER_EOF_" + Math.abs(content.hashCode());
    while (content.contains(marker)) marker += "X";
    String body = content.endsWith("\n") ? content : content + "\n";
    return "cat > " + path + " <<'" + marker + "'\n" + body + marker + "\n";
  }

  private String readAsset(String path) throws IOException {
    return assets.text(path);
  }

  private static Map<String, List<String>> sections(String out) {
    Map<String, List<String>> sections = new HashMap<>();
    List<String> current = null;
    for (String line : out.split("\n")) {
      line = line.trim();
      if (line.startsWith("@@")) sections.put(line.substring(2), current = new ArrayList<>());
      else if (current != null && !line.isEmpty()) current.add(line);
    }
    return sections;
  }

  private static String first(Map<String, List<String>> s, String key, String def) {
    List<String> v = s.get(key);
    return v == null || v.isEmpty() ? def : v.get(0);
  }
}
