// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.display;

import dev.mokomis.oppopilot.core.*;
import java.util.*;
import java.util.regex.*;

/**
 * Reads and writes the Netflix HDR spoof setting, manages Vector's scope for Netflix, and inspects
 * Netflix's non-sensitive DRM/deviceConfig state without ever reading account tokens or cookies.
 */
public final class NetflixHdrRepository {
  private static final String EMBER = VectorCli.EMBER;
  private static final String NETFLIX = NetflixHdrSettings.NETFLIX_PACKAGE;
  private static final String PREFS = "/data/data/" + NETFLIX + "/shared_prefs/nfxpref.xml";

  private final RootExecutor root;

  public NetflixHdrRepository(RootExecutor root) {
    this.root = root;
  }

  public static final class Status {
    public final String presetId;
    public final boolean hevcEnabled;
    public final boolean netflixInstalled;
    /** Vector's state for Ember ("enabled", "disabled", "absent"), or null when unreadable. */
    public final String emberModule;
    /** Whether com.netflix.mediaclient is in Ember's Vector scope, or null when unreadable. */
    public final Boolean inVectorScope;
    /** Last "Netflix HDR spoof active: ..." line from Vector's log, or empty. */
    public final String lastHookLine;
    /** Last "Netflix HEVC ..." line from Vector's log, or empty. */
    public final String lastHevcHookLine;
    /** Widevine provider from Netflix prefs (e.g. WIDEVINE_L1), or empty. */
    public final String cryptoProvider;
    /** Widevine systemId from Netflix prefs (e.g. 40625), or empty. */
    public final String systemId;
    /** Device prefix extracted from Netflix ESN (up to systemId; unique serial omitted), or empty. */
    public final String esnPrefix;
    /** Raw deviceConfig JSON string from Netflix prefs, or empty. */
    public final String deviceConfig;

    Status(
        String presetId,
        boolean hevcEnabled,
        boolean netflixInstalled,
        String emberModule,
        Boolean inVectorScope,
        String lastHookLine,
        String lastHevcHookLine,
        String cryptoProvider,
        String systemId,
        String esnPrefix,
        String deviceConfig) {
      this.presetId = presetId;
      this.hevcEnabled = hevcEnabled;
      this.netflixInstalled = netflixInstalled;
      this.emberModule = emberModule;
      this.inVectorScope = inVectorScope;
      this.lastHookLine = lastHookLine;
      this.lastHevcHookLine = lastHevcHookLine;
      this.cryptoProvider = cryptoProvider;
      this.systemId = systemId;
      this.esnPrefix = esnPrefix;
      this.deviceConfig = deviceConfig;
    }

    public boolean enabled() {
      return !NetflixHdrSettings.OFF.equals(presetId);
    }

    public boolean anyEnabled() {
      return enabled() || hevcEnabled;
    }

    public boolean widevineL1() {
      return "WIDEVINE_L1".equals(cryptoProvider);
    }

    public boolean hasHdrFlag() {
      String lower = deviceConfig.toLowerCase(Locale.ROOT);
      return lower.contains("hdr") || lower.contains("dolbyvision") || lower.contains("dolby_vision");
    }

    public boolean vectorReady() {
      return "enabled".equals(emberModule) && Boolean.TRUE.equals(inVectorScope);
    }
  }

  public Status read() throws Exception {
    VectorCli.Snapshot snap = VectorCli.cached(root);
    if (snap != null) {
      String out =
          root.run(
              Shell.guard()
                  + "echo @@prop\n"
                  + "getprop "
                  + NetflixHdrSettings.PROP
                  + "\n"
                  + "echo @@hevc\n"
                  + "getprop "
                  + NetflixHdrSettings.HEVC_PROP
                  + "\n"
                  + "echo @@installed\n"
                  + "if pm list packages "
                  + NETFLIX
                  + " | grep -qx 'package:"
                  + NETFLIX
                  + "'; then echo yes; else echo no; fi\n"
                  + "echo @@prefs\n"
                  + "if [ -f "
                  + PREFS
                  + " ]; then\n"
                  + " grep -E 'name=\"(nf_drm_crypto_provider|nf_drm_system_id|nf_drm_esn|deviceConfig)\"' "
                  + PREFS
                  + " || true\n"
                  + "fi\n");
      List<String> combinedLogs = new ArrayList<>();
      combinedLogs.addAll(snap.tailLogContaining("Netflix HDR spoof", 5));
      combinedLogs.addAll(snap.tailLogContaining("Netflix HEVC", 5));
      return parseWithVector(out, snap.emberModule(), snap.inScope(NETFLIX), combinedLogs);
    }
    return parse(
        root.run(
            Shell.guard()
                + VectorCli.SHELL_HELPER
                + "echo @@prop\n"
                + "getprop "
                + NetflixHdrSettings.PROP
                + "\n"
                + "echo @@hevc\n"
                + "getprop "
                + NetflixHdrSettings.HEVC_PROP
                + "\n"
                + "echo @@installed\n"
                + "if pm list packages "
                + NETFLIX
                + " | grep -qx 'package:"
                + NETFLIX
                + "'; then echo yes; else echo no; fi\n"
                + "echo @@modules\n"
                + "vcli --json modules ls\n"
                + "echo @@scope\n"
                + "vcli --json scope ls "
                + EMBER
                + "\n"
                + "echo @@log\n"
                + "vcli log cat | grep -E 'Netflix (HDR spoof|HEVC)' | tail -n 10 || true\n"
                + "echo @@prefs\n"
                + "if [ -f "
                + PREFS
                + " ]; then\n"
                + " grep -E 'name=\"(nf_drm_crypto_provider|nf_drm_system_id|nf_drm_esn|deviceConfig)\"' "
                + PREFS
                + " || true\n"
                + "fi\n"));
  }

  static Status parse(String out) {
    Map<String, List<String>> s = VectorCli.sections(out);
    Map<String, String> modules = VectorCli.listing(s.get("modules"), "PACKAGE", "STATUS");
    Map<String, String> scope = VectorCli.listing(s.get("scope"), "APP_PACKAGE", "USER_ID");
    String ember = modules == null ? null : modules.getOrDefault(EMBER, "absent");
    Boolean inScope = scope == null ? null : scope.containsKey(NETFLIX);
    return parseSections(s, ember, inScope, s.getOrDefault("log", Collections.emptyList()));
  }

  private static Status parseWithVector(
      String out, String ember, Boolean inScope, List<String> logLines) {
    return parseSections(VectorCli.sections(out), ember, inScope, logLines);
  }

  private static Status parseSections(
      Map<String, List<String>> s, String ember, Boolean inScope, List<String> logLines) {
    String presetId = NetflixHdrSettings.normalize(VectorCli.first(s, "prop", ""));
    boolean hevcEnabled = NetflixHdrSettings.hevcEnabled(VectorCli.first(s, "hevc", ""));
    boolean installed = "yes".equals(VectorCli.first(s, "installed", "no"));
    String lastHook = "";
    String lastHevcHook = "";
    for (int i = logLines.size() - 1; i >= 0; i--) {
      String line = logLines.get(i);
      if (lastHook.isEmpty()) {
        int idx = line.indexOf("Netflix HDR spoof");
        if (idx >= 0) lastHook = line.substring(idx).trim();
      }
      if (lastHevcHook.isEmpty()) {
        int idx = line.indexOf("Netflix HEVC");
        if (idx >= 0) lastHevcHook = line.substring(idx).trim();
      }
      if (!lastHook.isEmpty() && !lastHevcHook.isEmpty()) break;
    }
    String crypto = "", sysId = "", esnPrefix = "", devCfg = "";
    for (String line : s.getOrDefault("prefs", Collections.emptyList())) {
      String val = xmlStringValue(line, "nf_drm_crypto_provider");
      if (val != null) crypto = val;
      val = xmlStringValue(line, "nf_drm_system_id");
      if (val != null) sysId = val;
      val = xmlStringValue(line, "nf_drm_esn");
      if (val != null) esnPrefix = redactEsn(val);
      val = xmlStringValue(line, "deviceConfig");
      if (val != null) devCfg = val.replace("&quot;", "\"");
    }
    return new Status(
        presetId,
        hevcEnabled,
        installed,
        ember,
        inScope,
        lastHook,
        lastHevcHook,
        crypto,
        sysId,
        esnPrefix,
        devCfg);
  }

  /** Keeps only the non-unique ESN prefix (up through model and systemId), dropping the device hash. */
  static String redactEsn(String esn) {
    if (esn == null || esn.isEmpty()) return "";
    // e.g. NFANDROID1-PXA-T-OPPO=OPD2515-40625-<long unique device id>
    Matcher m = Pattern.compile("^([^\\s]+-[0-9]{4,8})-.*$").matcher(esn.trim());
    return m.matches() ? m.group(1) : esn.substring(0, Math.min(esn.length(), 40));
  }

  private static String xmlStringValue(String line, String name) {
    String prefix = "name=\"" + name + "\">";
    int start = line.indexOf(prefix);
    if (start < 0) return null;
    int end = line.indexOf("</string>", start + prefix.length());
    if (end < 0) return null;
    return line.substring(start + prefix.length(), end).trim();
  }

  /**
   * Saves the selected Netflix HDR spoof preset (or clears it for {@link NetflixHdrSettings#OFF}),
   * reads it back, rolls back on mismatch, and force-stops Netflix so the next launch uses it.
   */
  public String setPreset(String presetId) throws Exception {
    NetflixHdrSettings.check(presetId);
    String value = NetflixHdrSettings.OFF.equals(presetId) ? "" : presetId;
    root.run(
        Shell.guard()
            + Shell.lock("display")
            + "K="
            + NetflixHdrSettings.PROP
            + "\nold=$(getprop \"$K\")\n"
            + "setprop \"$K\" "
            + Shell.quote(value)
            + "\n[ \"$(getprop \"$K\")\" = "
            + Shell.quote(value)
            + " ] || { setprop \"$K\" \"$old\"; fail 'Could not save Netflix HDR preset.'; }\n"
            + "am force-stop "
            + NETFLIX
            + " 2>/dev/null || true\n"
            + "echo saved\n");
    return NetflixHdrSettings.OFF.equals(presetId)
        ? "Netflix HDR spoof turned off and Netflix stopped."
        : "Saved "
            + NetflixHdrSettings.labelFor(presetId)
            + " and stopped Netflix. Clear Netflix data if HDR doesn't refresh.";
  }

  /**
   * Enables or disables the Netflix HEVC hardware-codec override, verifies readback, rolls back on
   * mismatch, and force-stops Netflix so the next launch applies it (no reboot or data clear).
   */
  public String setHevcEnabled(boolean enabled) throws Exception {
    String value = enabled ? "1" : "";
    root.run(
        Shell.guard()
            + Shell.lock("display")
            + "K="
            + NetflixHdrSettings.HEVC_PROP
            + "\nold=$(getprop \"$K\")\n"
            + "setprop \"$K\" "
            + Shell.quote(value)
            + "\n[ \"$(getprop \"$K\")\" = "
            + Shell.quote(value)
            + " ] || { setprop \"$K\" \"$old\"; fail 'Could not save Netflix HEVC setting.'; }\n"
            + "am force-stop "
            + NETFLIX
            + " 2>/dev/null || true\n"
            + "echo saved\n");
    return enabled
        ? "Netflix HEVC hardware codec enabled and Netflix stopped. Open Netflix to verify Playback"
            + " Specification (no reboot or sign-out needed)."
        : "Netflix HEVC hardware codec override turned off and Netflix stopped.";
  }

  /**
   * Adds {@code com.netflix.mediaclient/0} to Ember's existing Vector scope without removing any
   * existing entries, and verifies readback. Takes effect on the next Netflix launch (no reboot).
   */
  public String enableVectorScope() throws Exception {
    root.run(
        Shell.guard()
            + Shell.lock("display")
            + VectorCli.SHELL_HELPER
            + "pm list packages "
            + NETFLIX
            + " | grep -qx 'package:"
            + NETFLIX
            + "' || fail 'Netflix is not installed.'\n"
            + VectorCli.addScopeScript(NETFLIX)
            + "am force-stop "
            + NETFLIX
            + " 2>/dev/null || true\n"
            + "echo ok\n",
        60);
    VectorCli.invalidate(root);
    return "Netflix added to Ember's Vector scope and stopped. No reboot required.";
  }

  /**
   * Clears Netflix's app data so it generates a fresh ESN and downloads a fresh {@code
   * deviceConfig} from Netflix's servers. Requires explicit user confirmation in the UI.
   */
  public String clearNetflixData() throws Exception {
    root.run(
        Shell.guard()
            + Shell.lock("display")
            + "pm list packages "
            + NETFLIX
            + " | grep -qx 'package:"
            + NETFLIX
            + "' || fail 'Netflix is not installed.'\n"
            + "pm clear "
            + NETFLIX
            + " | grep -qi 'Success' || fail 'Could not clear Netflix app data.'\n"
            + "echo ok\n");
    return "Netflix data cleared. Open Netflix and sign in again to check Playback Specification.";
  }
}
