// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.audio;

import dev.mokomis.oppopilot.core.*;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.regex.*;

/**
 * LHDC v3 allowlist: Bluetooth address prefixes added to ColorOS's interop list through a bind
 * mount. Owns {@code /data/adb/oppopilot/lhdc} and one startup helper; refuses to run beside the
 * separate LHDC Allowlist KernelSU module while that module is enabled.
 */
public final class LhdcRepository {
  static final String D = "/data/adb/oppopilot/lhdc";
  static final String STAGE = "/data/format_unclear/bt_interop";
  static final String BOOT = "/data/adb/post-fs-data.d/oppopilot-lhdc.sh";
  static final String SERVICE = "/data/adb/service.d/oppopilot-lhdc.sh";
  static final String SRC = "/system/etc/bluetooth/bt_interop_iot_list.conf";
  static final String MODULE = "/data/adb/modules/lhdc_allowlist";
  static final String PAIRED = "/data/misc/bluedroid/bt_config.conf";
  private static final Pattern PREFIX = Pattern.compile("[0-9a-f]{2}:[0-9a-f]{2}:[0-9a-f]{2}");

  private final AssetSource assets;
  private final RootExecutor root;

  public LhdcRepository(AssetSource assets, RootExecutor root) {
    this.assets = assets;
    this.root = root;
  }

  /** A paired Bluetooth device and the 3-byte prefix that would allow it. */
  public static final class Device {
    public final String name, prefix;

    Device(String name, String prefix) {
      this.name = name;
      this.prefix = prefix;
    }
  }

  public static final class State {
    /** Prefixes Ember has saved. */
    public final List<String> prefixes;

    public final boolean helper;

    /**
     * Whose bind is on the stock file, from mountinfo: "ours", "module" (the old LHDC Allowlist
     * module's, which Ember may replace), "other" (anything else; Ember won't touch it) or "none".
     */
    public final String mount;

    /** The codec Bluetooth is using right now, e.g. "LHDC V3", or "" when none is connected. */
    public final String codec;

    /** Last result line from the helper, e.g. "active …" or "error: …". */
    public final String status;

    /** The LHDC Allowlist module: "absent", "enabled", "disabled" or "removing". */
    public final String module;

    public final List<String> modulePrefixes;
    public final List<Device> paired;

    State(
        List<String> prefixes,
        boolean helper,
        String mount,
        String status,
        String codec,
        String module,
        List<String> modulePrefixes,
        List<Device> paired) {
      this.prefixes = prefixes;
      this.helper = helper;
      this.mount = mount;
      this.status = status;
      this.codec = codec;
      this.module = module;
      this.modulePrefixes = modulePrefixes;
      this.paired = paired;
    }

    public boolean active() {
      return helper && mount.equals("ours") && status.startsWith("active");
    }

    public boolean moduleBlocks() {
      return module.equals("enabled");
    }
  }

  /** Lowercases and checks one prefix ("40:ED:98" → "40:ed:98"); throws when it isn't one. */
  public static String prefix(String value) {
    String p = value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    if (!PREFIX.matcher(p).matches())
      throw new IllegalArgumentException("Use the first three bytes of the address, like 40:ed:98");
    return p;
  }

  public State read() throws Exception {
    return parse(
        root.run(
            Shell.guard()
                + "D="
                + D
                + "\necho @@prefixes\n[ ! -f \"$D/prefixes\" ] || cat \"$D/prefixes\"\n"
                + "echo @@helper\n[ ! -f "
                + BOOT
                + " ] || echo present\n"
                + NS
                + BIND
                + "echo @@mount\necho \"$bind\"\n"
                + "echo @@status\n[ ! -f \"$D/status\" ] || head -n 1 \"$D/status\"\n"
                + "echo @@module\nM="
                + MODULE
                + "\nif [ ! -d \"$M\" ]; then echo absent; elif [ -f \"$M/remove\" ]; then echo"
                + " removing; elif [ -f \"$M/disable\" ]; then echo disabled; else echo enabled;"
                + " fi\n"
                + "echo @@moduleprefixes\n[ ! -f \"$M/prefixes.txt\" ] || head -n 200"
                + " \"$M/prefixes.txt\"\n"
                // The module may be gone while its bind from this boot is still mounted: offer the
                // prefixes in that mounted list too.
                + "[ \"$bind\" != module ] || ns sed -n '/^\\[OplusA2dpEnableLhdcV3Codec\\]/,/^\\[/p' "
                + SRC
                + " | grep '^AddressBlacklist=' | cut -d= -f2 | tr ',' '\\n' | head -n 200\n"
                + "echo @@codec\n" + CODEC
                + "echo @@paired\n[ ! -f "
                + PAIRED
                + " ] || awk '/^\\[/ { a = $0 } /^Name *=/ { n = $0; sub(/^Name *= */, \"\", n);"
                + " print a \"|\" n }' "
                + PAIRED
                + "\n"));
  }

  static State parse(String out) {
    Map<String, List<String>> s = VectorCli.sections(out);
    List<Device> paired = new ArrayList<>();
    Pattern entry = Pattern.compile("^\\[([0-9a-fA-F]{2}(?::[0-9a-fA-F]{2}){5})\\]\\|(.*)$");
    for (String line : s.getOrDefault("paired", List.of())) {
      Matcher m = entry.matcher(line.trim());
      if (m.matches())
        paired.add(new Device(m.group(2).trim(), m.group(1).substring(0, 8).toLowerCase(Locale.ROOT)));
    }
    return new State(
        prefixes(s.get("prefixes")),
        s.getOrDefault("helper", List.of()).contains("present"),
        VectorCli.first(s, "mount", "none"),
        VectorCli.first(s, "status", "off"),
        VectorCli.first(s, "codec", ""),
        VectorCli.first(s, "module", "absent"),
        prefixes(s.get("moduleprefixes")),
        paired);
  }

  /** Valid prefixes from a file's lines, ignoring comments and anything malformed. */
  static List<String> prefixes(List<String> lines) {
    Set<String> out = new TreeSet<>();
    if (lines != null)
      for (String l : lines) {
        String t = l.trim().toLowerCase(Locale.ROOT);
        if (PREFIX.matcher(t).matches()) out.add(t);
      }
    return new ArrayList<>(out);
  }

  /**
   * Saves the prefixes, installs the startup helper and applies the list now. An empty list removes
   * everything. If the result can't be read back, the previous list is put back and reapplied.
   */
  public String save(Collection<String> wanted) throws Exception {
    Set<String> clean = new TreeSet<>();
    for (String p : wanted) clean.add(prefix(p));
    if (clean.isEmpty()) return remove();
    byte[] list = (String.join("\n", clean) + "\n").getBytes(StandardCharsets.UTF_8);
    byte[] script = assets.read("oppopilot/audio/lhdc.sh");
    StringBuilder check = new StringBuilder();
    for (String p : clean)
      check.append("ns grep -q '^AddressBlacklist=.*").append(p).append("' ").append(SRC).append(" || ok=0\n");
    root.run(
        Shell.guard()
            + Shell.lock("lhdc")
            + common()
            + "[ -d \"$D\" ] || { mkdir \"$D\"; chmod 700 \"$D\"; }\n"
            + "[ ! -f \"$D/prefixes\" ] || cp \"$D/prefixes\" \"$LOCK/previous\"\n"
            + Shell.stage(D + "/lhdc.next", script)
            + Shell.stage(D + "/prefixes.next", list)
            + "chmod 700 \"$D/lhdc.next\"\nmv -f \"$D/lhdc.next\" \"$D/lhdc.sh\"\n"
            + "mv -f \"$D/prefixes.next\" \"$D/prefixes\"\n"
            + "cp \"$D/lhdc.sh\" \"$D/boot.next\"\n"
            + BootHook.installFromStaged(D + "/boot.next", BOOT, D + "/boot.sha", "755")
            + BootHook.installTripwireClearer(
                SERVICE, "# OppoPilot managed lhdc-v1", D + "/boot-pending")
            + "ok=1\nns sh \"$D/lhdc.sh\" apply || ok=0\n"
            + "mounted_in_init || ok=0\n"
            + check
            + "if [ \"$ok\" != 1 ]; then\n"
            + " why=$(head -n 1 \"$D/status\" 2>/dev/null || echo unknown)\n"
            + " if [ -f \"$LOCK/previous\" ]; then cp \"$LOCK/previous\" \"$D/prefixes\"; else rm -f"
            + " \"$D/prefixes\"; fi\n"
            + " ns sh \"$D/lhdc.sh\" || true\n"
            + " fail \"The list could not be applied ($why); the previous list was put back.\"\n"
            + "fi\necho applied\n");
    return "Saved and applied. Turn Bluetooth off and on, then reconnect the headphones.";
  }

  /** The current A2DP codec name from the Bluetooth service, independent of Ember's own records. */
  static final String CODEC =
      "dumpsys bluetooth_manager 2>/dev/null | grep -m 1 'mCodecConfig: {codecName:' | sed -E"
          + " 's/.*codecName:([^,]*),.*/\\1/' || true\n";

  /**
   * Turns Bluetooth off and on so the stack reads the interop list again, waits for it to come
   * back, and reports the codec in use (headphones reconnect on their own, which can take a moment).
   */
  public String restartBluetooth() throws Exception {
    String out =
        root.run(
            Shell.guard()
                + "[ \"$(settings get global bluetooth_on)\" != 0 ] || fail 'Bluetooth is off. Turn it"
                + " on first.'\n"
                + "svc bluetooth disable >/dev/null 2>&1 || fail 'Android refused to turn Bluetooth"
                + " off.'\n"
                + "n=0; while [ \"$(settings get global bluetooth_on)\" != 0 ] && [ $n -lt 10 ]; do"
                + " sleep 1; n=$((n+1)); done\n"
                + "sleep 2\n"
                + "svc bluetooth enable >/dev/null 2>&1 || fail 'Android refused to turn Bluetooth on"
                + " again. Turn it on in Settings.'\n"
                + "n=0; while [ \"$(settings get global bluetooth_on)\" = 0 ] && [ $n -lt 15 ]; do"
                + " sleep 1; n=$((n+1)); done\n"
                + "[ \"$(settings get global bluetooth_on)\" != 0 ] || fail 'Bluetooth did not come"
                + " back on. Turn it on in Settings.'\n"
                + "n=0; c=''; while [ -z \"$c\" ] && [ $n -lt 15 ]; do sleep 1; n=$((n+1)); c=$("
                + CODEC.trim()
                + "); done\n"
                + "echo \"codec=$c\"\n",
            60);
    String codec = out.replaceAll("(?s).*codec=", "").trim();
    return codec.isEmpty()
        ? "Bluetooth restarted. No headphones reconnected yet; check the codec once they do."
        : "Bluetooth restarted. Codec in use: " + codec + ".";
  }

  /** Removes the bind, the startup helper and Ember's LHDC state. */
  public String remove() throws Exception {
    root.run(
        Shell.guard()
            + Shell.lock("lhdc")
            + common()
            + "rm -f \"$B\"\n"
            + BootHook.removeIfMarked(SERVICE, "# OppoPilot managed lhdc-v1")
            + "if [ -d \"$D\" ]; then rm -f \"$D/prefixes\" \"$D/boot-pending\"; [ ! -f \"$D/lhdc.sh\" ] || ns sh"
            + " \"$D/lhdc.sh\" apply || true; fi\n"
            + "if mounted_in_init && [ -f \"$D/bt_interop_iot_list.conf\" ] && ns cmp -s"
            + " \"$D/bt_interop_iot_list.conf\" \"$S\"; then fail 'The Ember list is still"
            + " mounted; nothing else was removed.'; fi\n"
            + "if [ ! -L "
            + STAGE
            + " ]; then rm -rf "
            + STAGE
            + "; fi\n"
            + "rm -rf \"$D\"\necho removed\n");
    return "Removed. Turn Bluetooth off and on to go back to the stock list.";
  }

  /**
   * Classifies the bind on the stock file by its source path in mountinfo (paths there are
   * relative to the /data filesystem): Ember's own, the old module's (possibly deleted), another
   * tool's, or none. Sets {@code $bind}.
   */
  /**
   * Runs a command in init's mount namespace, where Bluetooth and the rest of Android see mounts.
   * Ember's root shell may have its own namespace, so a mount made there could stay invisible.
   */
  static final String NS =
      "ns() { if [ -x /system/bin/nsenter ]; then /system/bin/nsenter -t 1 -m -- \"$@\"; else \"$@\";"
          + " fi; }\n";

  /** Whether something is bind-mounted on the stock file as Android (init's namespace) sees it. */
  static final String MOUNTED = "mounted_in_init() { grep -q \" $S \" /proc/1/mounts; }\n";

  static final String BIND =
      "bind=$(awk -v t="
          + SRC
          + " '$5 == t { r = $4 } END { print r }' /proc/1/mountinfo)\n"
          + "case \"$bind\" in '') bind=none ;;"
          + " /format_unclear/bt_interop/*|/adb/oppopilot/lhdc/*) bind=ours ;;"
          + " /adb/modules/lhdc_allowlist/*) bind=module ;; *) bind=other ;; esac\n";

  /**
   * Paths plus the ownership and conflict checks every write shares: no symlinked state, the
   * startup helper unchanged since Ember wrote it, and the separate module not enabled.
   */
  private static String common() {
    return NS
        + MOUNTED
        + "D="
        + D
        + "\nB="
        + BOOT
        + "\nSV="
        + SERVICE
        + "\nS="
        + SRC
        + "\nM="
        + MODULE
        + "\n[ ! -L \"$D\" ] && [ ! -L \"$B\" ] && [ ! -L \"$SV\" ] || fail 'Unsafe LHDC path'\n"
        + "if [ -d \"$M\" ] && [ ! -f \"$M/disable\" ] && [ ! -f \"$M/remove\" ]; then fail 'The"
        + " LHDC Allowlist module is enabled. Turn it off in KernelSU → Modules first (Ember"
        + " imports its list); nothing was changed.'; fi\n"
        + BIND
        + "[ \"$bind\" != other ] || fail 'Another tool has mounted its own Bluetooth interop list;"
        + " nothing was changed.'\n"
        + BootHook.verifyOptionalSha(
            BOOT,
            D + "/boot.sha",
            "The LHDC startup helper was changed outside Ember; nothing was changed.");
  }
}
