// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.google;

import dev.mokomis.oppopilot.core.*;
import java.util.*;
import java.util.regex.*;

/**
 * Reads and writes the Google integration settings. Settings are system properties that only root
 * can set; every write is read back and the previous value restored when the readback differs.
 * Turning anything on is refused while the separate ColorCTS module is enabled in Vector, because
 * both would hook the same methods.
 */
public final class GoogleRepository {
  static final String GSA = "com.google.android.googlequicksearchbox";
  static final String BARD = "com.google.android.apps.bard";
  static final String COLORCTS = "com.parallelc.coloroscts";
  /** The HyperOS module by the same author; it hooks the same contextual search service. */
  static final String MICTS = "com.parallelc.micts";
  static final String ROLE = "android.app.role.ASSISTANT";
  static final String STATE = "/data/adb/oppopilot/google";

  /**
   * Breeno, ColorOS's own assistant, competes with Google for the gesture bar, the power button and
   * the wake word: the assistant and its screen recognition. ColorOS's general AI engine
   * (com.oplus.aiunit) is deliberately left alone: other features such as photo editing and text
   * scanning use it too.
   */
  static final String[] BREENO = {
    "com.heytap.speechassist", "com.coloros.colordirectservice"
  };

  static PackageSwitch breeno(RootExecutor root) {
    return new PackageSwitch(root, STATE + "/breeno-disabled", BREENO);
  }

  /** The switches that replace a Breeno function; Breeno is off while any of them is on. */
  static final String[] REPLACES_BREENO = {
    GoogleSettings.CTS, GoogleSettings.CORNER_ASSIST, GoogleSettings.HOTWORD, GoogleSettings.POWER_KEY
  };

  /**
   * After the properties are written: disable Breeno while any Google assistant switch is on,
   * otherwise re-enable only the Breeno packages Ember disabled.
   */
  private static String breenoFollows() {
    StringBuilder s = new StringBuilder("any=0\n");
    for (String k : REPLACES_BREENO) s.append("[ \"$(getprop ").append(k).append(")\" != 1 ] || any=1\n");
    return s.append("if [ \"$any\" = 1 ]; then\n")
        .append(breeno(null).disableScript())
        .append("else\n")
        .append(breeno(null).enableScript(false))
        .append("fi\n")
        .toString();
  }
  static final String EMBER = VectorCli.EMBER;
  static final String COLORCTS_PREFS = "/data/data/" + COLORCTS + "/shared_prefs/settings.xml";

  /** Processes Ember's Google hooks run in, as named in their log lines and Vector's scope. */
  static final String[][] PROCESSES = {
    {"system", "system", "System Framework"},
    {"systemui", "com.android.systemui", "System UI"},
    {"launcher", "com.android.launcher", "System Launcher"},
    {"google", GSA, "Google app"},
  };

  private final RootExecutor root;

  public GoogleRepository(RootExecutor root) {
    this.root = root;
  }

  /** Shell test: Vector's module list says this package is enabled. */
  private static String enabledInVector(String pkg) {
    return "vcli --json modules ls | tr -d ' \\n' | grep -q '\"PACKAGE\":\""
        + pkg
        + "\",\"UID\":[0-9]*,\"STATUS\":\"enabled\"'";
  }

  /** Fails when Vector's module list says ColorCTS or MiCTS is enabled. */
  private static final String NO_COLORCTS =
      VectorCli.SHELL_HELPER
          + "if "
          + enabledInVector(COLORCTS)
          + " || "
          + enabledInVector(MICTS)
          + "; then fail 'ColorCTS or MiCTS is still enabled in Vector. Use Set up Vector on the"
          + " Google Integrations page, or turn them off there; nothing was changed.'; fi\n";

  /** Read-only snapshot of settings, prerequisites and hook evidence. */
  public static final class Status {
    public final Map<String, String> raw;
    public final Map<String, Integer> values;

    /** "enabled", "disabled" or "absent". */
    public final String googleApp;

    /** Gemini app state: "enabled", "disabled" or "absent". The assistant session routes to it. */
    public final String geminiApp;

    public final String assistant, voiceService;
    public final boolean colorCtsInstalled, colorCtsPrefs;

    /** Vector's state for ColorCTS: "enabled", "disabled", "absent", or null when unknown. */
    public final String colorCtsModule;

    /** Vector's state for MiCTS, or null when unknown. */
    public final String miCtsModule;

    /**
     * Android and ColorOS settings the integrations rely on: "role" (assistant role holder),
     * "wakeup" (speech_assist_power_wakeup), "structure" and "screenshot" (assist_*_enabled).
     */
    public final Map<String, String> device;

    /** Breeno's packages and which of them Ember disabled. */
    public PackageSwitch.State breeno;

    /** Vector's state for Ember, or null when unknown. */
    public final String emberModule;

    /** Ember's scope in Vector, or null when it couldn't be read. */
    public final Set<String> scope;

    /** Process labels whose hooks logged "ready" in this boot. */
    public final Set<String> ready;

    Status(
        Map<String, String> raw,
        String googleApp,
        String geminiApp,
        String assistant,
        String voiceService,
        boolean colorCtsInstalled,
        boolean colorCtsPrefs,
        String colorCtsModule,
        String miCtsModule,
        Map<String, String> device,
        String emberModule,
        Set<String> scope,
        Set<String> ready) {
      this.raw = raw;
      this.values = GoogleSettings.effective(raw);
      this.googleApp = googleApp;
      this.geminiApp = geminiApp;
      this.assistant = assistant;
      this.voiceService = voiceService;
      this.colorCtsInstalled = colorCtsInstalled;
      this.colorCtsPrefs = colorCtsPrefs;
      this.colorCtsModule = colorCtsModule;
      this.miCtsModule = miCtsModule;
      this.device = device;
      this.emberModule = emberModule;
      this.scope = scope;
      this.ready = ready;
    }

    public boolean on(String key) {
      return values.get(key) == 1;
    }

    public boolean googleAssistantDefault() {
      return assistant.startsWith(GSA + "/") && GSA.equals(device.get("role"));
    }

    /** "Use text from screen" and "Use screenshot" are both on. */
    public boolean screenContext() {
      return "1".equals(device.get("structure")) && "1".equals(device.get("screenshot"));
    }

    /** A conflicting module is enabled in Vector. */
    public boolean conflict() {
      return "enabled".equals(colorCtsModule) || "enabled".equals(miCtsModule);
    }

    /** Whether Set up Vector has anything to do. */
    public boolean vectorNeedsSetup() {
      return conflict()
          || (emberModule != null && !emberModule.equals("enabled"))
          || !missingScope().isEmpty();
    }

    /** Whether Ember has never written any Google setting (nothing to lose by importing). */
    public boolean untouched() {
      for (String v : raw.values()) if (!v.isEmpty()) return false;
      return true;
    }

    /** Process labels not ticked in Ember's Vector scope; empty when unknown. */
    public List<String> missingScope() {
      List<String> missing = new ArrayList<>();
      if (scope == null) return missing;
      for (String[] p : PROCESSES) if (!scope.contains(p[1])) missing.add(p[2]);
      return missing;
    }
  }

  /** Lightweight prop-only read used by Dashboard cards without spawning pm/settings/VectorCli. */
  public Map<String, Integer> readSwitchValues() throws Exception {
    String out =
        root.run(
            Shell.guard()
                + "getprop | grep '^\\["
                + GoogleSettings.PREFIX.replace(".", "\\.")
                + "' || true\n");
    return GoogleSettings.effective(GoogleSettings.parseGetprop(out));
  }

  public Status read() throws Exception {
    VectorCli.Snapshot snap = VectorCli.cached(root);
    String baseScript =
        Shell.guard()
            + "echo @@props\n"
            + "getprop | grep '^\\["
            + GoogleSettings.PREFIX.replace(".", "\\.")
            + "' || true\n"
            + "echo @@google\n"
            + "if pm list packages -e "
            + GSA
            + " | grep -qx 'package:"
            + GSA
            + "'; then echo enabled; elif pm list packages "
            + GSA
            + " | grep -qx 'package:"
            + GSA
            + "'; then echo disabled; else echo absent; fi\n"
            + "echo @@gemini\n"
            + "if pm list packages -e "
            + BARD
            + " | grep -qx 'package:"
            + BARD
            + "'; then echo enabled; elif pm list packages "
            + BARD
            + " | grep -qx 'package:"
            + BARD
            + "'; then echo disabled; else echo absent; fi\n"
            + "echo @@assistant\nsettings get secure assistant\n"
            + "echo @@voice\nsettings get secure voice_interaction_service\n"
            + "echo @@role\ncmd role get-role-holders "
            + ROLE
            + " 2>/dev/null | head -n 1\n"
            + "echo @@wakeup\nsettings get secure speech_assist_power_wakeup\n"
            + "echo @@structure\nsettings get secure assist_structure_enabled\n"
            + "echo @@screenshot\nsettings get secure assist_screenshot_enabled\n"
            + "echo @@colorcts\n"
            + "if pm list packages "
            + COLORCTS
            + " | grep -qx 'package:"
            + COLORCTS
            + "'; then echo installed; fi\n"
            + "[ ! -f "
            + COLORCTS_PREFS
            + " ] || echo prefs\n"
            + "echo @@breeno\n"
            + breeno(null).readScript();
    if (snap != null) {
      Map<String, List<String>> s = VectorCli.sections(root.run(baseScript));
      Set<String> ready = new TreeSet<>();
      Pattern p = Pattern.compile("Google integrations ready in ([a-z]+)");
      for (String line : snap.logLines) {
        Matcher m = p.matcher(line);
        if (m.find()) ready.add(m.group(1));
      }
      return buildStatus(s, snap.modules, snap.scope, ready);
    }
    return parse(
        root.run(
            baseScript
                + VectorCli.SHELL_HELPER
                + "echo @@log\n"
                + "vcli log cat | grep -oE 'Google integrations ready in [a-z]+' | sort -u || true\n"
                + "echo @@modules\nvcli --json modules ls\n"
                + "echo @@scope\nvcli --json scope ls "
                + EMBER
                + "\n"));
  }

  static Status parse(String out) {
    Map<String, List<String>> s = VectorCli.sections(out);
    Set<String> ready = new TreeSet<>();
    for (String line : s.getOrDefault("log", List.of())) {
      Matcher m = Pattern.compile("ready in ([a-z]+)$").matcher(line);
      if (m.find()) ready.add(m.group(1));
    }
    Map<String, String> modules = VectorCli.listing(s.get("modules"), "PACKAGE", "STATUS");
    Map<String, String> scopeRows = VectorCli.listing(s.get("scope"), "APP_PACKAGE", "USER_ID");
    return buildStatus(s, modules, scopeRows, ready);
  }

  private static Status buildStatus(
      Map<String, List<String>> s,
      Map<String, String> modules,
      Map<String, String> scopeRows,
      Set<String> ready) {
    Map<String, String> raw =
        GoogleSettings.parseGetprop(String.join("\n", s.getOrDefault("props", List.of())));
    String google = VectorCli.first(s, "google", "absent");
    String gemini = VectorCli.first(s, "gemini", "absent");
    String assistant = VectorCli.first(s, "assistant", "");
    String voice = VectorCli.first(s, "voice", "");
    if (assistant.equals("null")) assistant = "";
    if (voice.equals("null")) voice = "";
    List<String> cts = s.getOrDefault("colorcts", List.of());
    Map<String, String> device = new HashMap<>();
    PackageSwitch.State breenoState =
        breeno(null).parse(String.join("\n", s.getOrDefault("breeno", List.of())));
    for (String k : new String[] {"role", "wakeup", "structure", "screenshot"})
      device.put(k, VectorCli.first(s, k, ""));
    Status st = new Status(
        raw,
        google,
        gemini,
        assistant,
        voice,
        cts.contains("installed"),
        cts.contains("prefs"),
        modules == null ? null : modules.getOrDefault(COLORCTS, "absent"),
        modules == null ? null : modules.getOrDefault(MICTS, "absent"),
        device,
        modules == null ? null : modules.getOrDefault(EMBER, "absent"),
        scopeRows == null ? null : scopeRows.keySet(),
        ready);
    st.breeno = breenoState;
    return st;
  }

  /**
   * Saves one setting. Switching something off is always allowed; anything else is refused while
   * ColorCTS is enabled in Vector. Hey Google also updates the voice service, and Circle to Search
   * and Hey Google stop the Google app so it picks up the change when it next starts.
   */
  public String set(String key, int value) throws Exception {
    GoogleSettings.check(key, value);
    boolean turningOff = GoogleSettings.isSwitch(key) && value == 0;
    StringBuilder script =
        new StringBuilder(Shell.guard()).append(Shell.lock("google"));
    if (!turningOff) script.append(NO_COLORCTS);
    script
        .append("K=")
        .append(key)
        .append("\nV=")
        .append(value)
        .append("\nold=$(getprop \"$K\")\n")
        .append("setprop \"$K\" \"$V\"\n")
        .append("[ \"$(getprop \"$K\")\" = \"$V\" ] || { setprop \"$K\" \"$old\"; fail 'The")
        .append(" setting did not save; nothing was changed.'; }\n");
    if (key.equals(GoogleSettings.CTS)) script.append(secureToggle("circle_to_search_enable_navi", "circle-navi.original", value == 1));
    if (key.equals(GoogleSettings.CORNER_ASSIST)) script.append(secureToggle("circle_to_search_corner_assist_enable_navi", "corner-assist.original", value == 1));
    if (key.equals(GoogleSettings.HOTWORD)) script.append(voiceService(value == 1));
    if (key.equals(GoogleSettings.POWER_KEY)) script.append(powerWakeup(value == 1));
    if (key.equals(GoogleSettings.CTS) || key.equals(GoogleSettings.HOTWORD))
      script.append(stopGoogleApp());
    if (Arrays.asList(REPLACES_BREENO).contains(key)) script.append(breenoFollows());
    script.append("echo saved\n");
    root.run(script.toString());
    return "Saved.";
  }

  /** Writes every value at once, e.g. from ColorCTS. Rolls all of them back if any readback fails. */
  public String setAll(Map<String, Integer> values) throws Exception {
    StringBuilder script =
        new StringBuilder(Shell.guard()).append(Shell.lock("google")).append(NO_COLORCTS);
    StringBuilder rollback = new StringBuilder();
    for (String key : GoogleSettings.KEYS) {
      Integer v = values.get(key);
      if (v == null) continue;
      GoogleSettings.check(key, v);
      String var = "old_" + key.substring(GoogleSettings.PREFIX.length());
      script.append(var).append("=$(getprop ").append(key).append(")\n");
      rollback.append("setprop ").append(key).append(" \"$").append(var).append("\"; ");
    }
    script.append("undo() { ").append(rollback).append("}\n");
    for (String key : GoogleSettings.KEYS) {
      Integer v = values.get(key);
      if (v == null) continue;
      script
          .append("setprop ")
          .append(key)
          .append(' ')
          .append(v)
          .append("\n[ \"$(getprop ")
          .append(key)
          .append(")\" = ")
          .append(v)
          .append(" ] || { undo; fail 'A setting did not save; all were put back.'; }\n");
    }
    Integer cts = values.get(GoogleSettings.CTS);
    if (cts != null) script.append(secureToggle("circle_to_search_enable_navi", "circle-navi.original", cts == 1));
    Integer corner = values.get(GoogleSettings.CORNER_ASSIST);
    if (corner != null) script.append(secureToggle("circle_to_search_corner_assist_enable_navi", "corner-assist.original", corner == 1));
    Integer hotword = values.get(GoogleSettings.HOTWORD);
    if (hotword != null) script.append(voiceService(hotword == 1));
    Integer power = values.get(GoogleSettings.POWER_KEY);
    if (power != null) script.append(powerWakeup(power == 1));
    script.append(stopGoogleApp()).append(breenoFollows()).append("echo saved\n");
    root.run(script.toString());
    return "Saved.";
  }

  /** Turns every switch off and returns the times to their defaults. */
  public String resetAll() throws Exception {
    StringBuilder script = new StringBuilder(Shell.guard()).append(Shell.lock("google"));
    for (String key : GoogleSettings.KEYS)
      script
          .append("setprop ")
          .append(key)
          .append(" ''\n[ -z \"$(getprop ")
          .append(key)
          .append(")\" ] || fail 'Could not clear ")
          .append(key)
          .append("'\n");
    script
        .append(secureToggle("circle_to_search_enable_navi", "circle-navi.original", false))
        .append(secureToggle("circle_to_search_corner_assist_enable_navi", "corner-assist.original", false))
        .append(voiceService(false))
        .append(powerWakeup(false))
        .append(breeno(null).enableScript(false))
        .append(stopGoogleApp())
        .append("echo reset\n");
    root.run(script.toString());
    return "Reset.";
  }

  /** ColorCTS's saved settings, read through root from its private storage. */
  public Map<String, Integer> colorCtsSettings() throws Exception {
    String xml =
        root.run(
            Shell.guard()
                + "[ -f "
                + COLORCTS_PREFS
                + " ] || fail 'ColorCTS has no saved settings; its defaults apply.'\n"
                + "head -c 65536 "
                + COLORCTS_PREFS
                + "\n");
    return GoogleSettings.fromColorCts(xml);
  }

  /**
   * Hey Google needs Google's voice interaction service. Android drops it at startup for a Google
   * app that isn't a system app; the system_server hook restores it after later soft reboots while
   * the setting is on. Here: set it now from the selected assistant, or clear it when it's Google's.
   */
  private static String voiceService(boolean on) {
    return "cur=$(settings get secure voice_interaction_service)\n"
        + "asst=$(settings get secure assistant)\n"
        + (on
            ? "case \"$asst\" in "
                + GSA
                + "/*) case \"$cur\" in ''|null) settings put secure voice_interaction_service"
                + " \"$asst\"\n [ \"$(settings get secure voice_interaction_service)\" = \"$asst\" ]"
                + " || echo 'Voice service not restored; it will be after a soft reboot.' ;; esac ;;"
                + " esac\n"
            : "case \"$cur\" in "
                + GSA
                + "/*) settings put secure voice_interaction_service '' ;; esac\n");
  }

  /**
   * ColorOS only passes a held power button to the speech assistant while its own "press and hold
   * the power button" switch (speech_assist_power_wakeup) is on. Turning the power-button setting
   * on switches it on and keeps the earlier value; turning it off puts that value back.
   */
  private static String powerWakeup(boolean on) {
    String get = "settings get secure speech_assist_power_wakeup";
    String keep = STATE + "/power-wakeup.original";
    return "mkdir -p " + STATE + "\nchmod 700 " + STATE + "\n"
        + (on
            ? "cur=$(" + get + ")\n"
                + "if [ \"$cur\" != 1 ]; then\n"
                + " [ -f " + keep + " ] || printf '%s' \"$cur\" > " + keep + "\n"
                + " settings put secure speech_assist_power_wakeup 1\n"
                + " [ \"$(" + get + ")\" = 1 ] || fail 'ColorOS refused the power-button assistant"
                + " switch.'\n"
                + "fi\n"
            : "if [ -f " + keep + " ]; then\n"
                + " o=$(cat " + keep + ")\n"
                + " case \"$o\" in ''|null) settings delete secure speech_assist_power_wakeup"
                + " >/dev/null ;; *[!0-9]*) ;; *) settings put secure speech_assist_power_wakeup"
                + " \"$o\" ;; esac\n"
                + " rm -f " + keep + "\n"
                + "fi\n");
  }

  /**
   * Keeps a ColorOS Secure navigation switch enabled while the corresponding Ember toggle is on,
   * preserving and restoring its original value when turned off.
   */
  private static String secureToggle(String setting, String backupName, boolean on) {
    String get = "settings get secure " + setting;
    String keep = STATE + "/" + backupName;
    return "mkdir -p " + STATE + "\nchmod 700 " + STATE + "\n"
        + (on
            ? "cur=$(" + get + ")\n"
                + "if [ \"$cur\" != 1 ]; then\n"
                + " [ -f " + keep + " ] || printf '%s' \"$cur\" > " + keep + "\n"
                + " settings put secure " + setting + " 1 >/dev/null 2>&1 || true\n"
                + "fi\n"
            : "if [ -f " + keep + " ]; then\n"
                + " o=$(cat " + keep + ")\n"
                + " case \"$o\" in ''|null) settings delete secure " + setting
                + " >/dev/null 2>&1 || true ;; *[!0-9]*) ;; *) settings put secure " + setting
                + " \"$o\" >/dev/null 2>&1 || true ;; esac\n"
                + " rm -f " + keep + "\n"
                + "fi\n");
  }

  /** Android's role command, then an independent readback of the role and the assistant setting. */
  public String makeGoogleAssistant() throws Exception {
    root.run(
        Shell.guard()
            + Shell.lock("google")
            + "pm list packages -e " + GSA + " | grep -qx 'package:" + GSA + "' || fail 'Enable the"
            + " Google app first.'\n"
            + "cmd role add-role-holder --user 0 " + ROLE + " " + GSA + " 0 >/dev/null 2>&1 ||"
            + " cmd role add-role-holder " + ROLE + " " + GSA + " >/dev/null 2>&1 || true\n"
            + "cmd role get-role-holders " + ROLE + " | grep -qx " + GSA + " || fail 'Android"
            + " refused to make Google the assistant. Choose it in Settings → Apps → Default apps →"
            + " Digital assistant app.'\n"
            + "case \"$(settings get secure assistant)\" in " + GSA + "/*) ;; *) fail 'Google holds"
            + " the assistant role, but the assistant setting did not follow. Choose it in Settings"
            + " → Apps → Default apps → Digital assistant app.' ;; esac\n"
            + "echo ok\n");
    return "Google is now the default digital assistant.";
  }

  /** Turns on "Use text from screen" and "Use screenshot" for the assistant, read back. */
  public String allowScreenContext() throws Exception {
    root.run(
        Shell.guard()
            + Shell.lock("google")
            + "for k in assist_structure_enabled assist_screenshot_enabled; do\n"
            + " settings put secure \"$k\" 1\n"
            + " [ \"$(settings get secure \"$k\")\" = 1 ] || fail \"Could not turn on $k\"\n"
            + "done\necho ok\n");
    return "The assistant can now use the screen's text and a screenshot.";
  }

  /** Enables the Google app (China firmware ships it disabled), read back. */
  public String enableGoogleApp() throws Exception {
    root.run(
        Shell.guard()
            + "pm list packages " + GSA + " | grep -qx 'package:" + GSA + "' || fail 'The Google app"
            + " is not installed. Install it from a trusted store first.'\n"
            + "pm enable " + GSA + " >/dev/null\n"
            + "pm list packages -e " + GSA + " | grep -qx 'package:" + GSA + "' || fail 'The Google"
            + " app is still disabled.'\n"
            + "echo ok\n");
    return "The Google app is enabled.";
  }

  /**
   * Re-enables Gemini. The Google app routes the assistant/voice session through it, so disabling it
   * breaks the power button and Hey Google. Re-enabling alone doesn't restore the live session, so
   * the caller should prompt a soft reboot afterwards.
   */
  public String enableGemini() throws Exception {
    root.run(
        Shell.guard()
            + "pm list packages " + BARD + " | grep -qx 'package:" + BARD + "' || fail 'Gemini is"
            + " not installed.'\n"
            + "pm enable " + BARD + " >/dev/null\n"
            + "pm list packages -e " + BARD + " | grep -qx 'package:" + BARD + "' || fail 'Gemini is"
            + " still disabled.'\n"
            + "echo ok\n");
    return "Gemini enabled. Soft reboot to restore the power button and Hey Google.";
  }

  /**
   * Prepares Vector: turns off ColorCTS and MiCTS if enabled, turns Ember on, and saves Ember's
   * scope as what it had plus the four processes the integrations need. Saving the scope again also
   * refreshes Vector's cache, which can go stale after re-rooting. Everything is read back; the
   * change loads at the next soft reboot.
   */
  public String setUpVector() throws Exception {
    StringBuilder need = new StringBuilder();
    StringBuilder check = new StringBuilder();
    for (String[] p : PROCESSES) {
      need.append(' ').append(p[1]).append("/0");
      check
          .append("printf '%s' \"$after\" | grep -q '\"APP_PACKAGE\":\"")
          .append(p[1])
          .append("\"' || fail 'Vector did not save ")
          .append(p[2])
          .append(" in Ember'\"'\"'s scope.'\n");
    }
    root.run(
        Shell.guard()
            + Shell.lock("google")
            + VectorCli.SHELL_HELPER
            + "[ -f \"$APK\" ] || fail 'Vector is not installed.'\n"
            + "if " + enabledInVector(COLORCTS) + "; then vcli modules disable " + COLORCTS
            + " >/dev/null; fi\n"
            + "if " + enabledInVector(MICTS) + "; then vcli modules disable " + MICTS
            + " >/dev/null; fi\n"
            + "vcli modules enable " + EMBER + " >/dev/null\n"
            + "cur=$(vcli --json scope ls " + EMBER + " | tr -d ' \\n' | grep -oE"
            + " '\"APP_PACKAGE\":\"[A-Za-z0-9._]+\",\"USER_ID\":[0-9]+' | sed -E"
            + " 's/\"APP_PACKAGE\":\"([^\"]+)\",\"USER_ID\":([0-9]+)/\\1\\/\\2/' || true)\n"
            + "list=$(printf '%s\\n' $cur" + need + " | sort -u | tr '\\n' ' ')\n"
            + "vcli scope set " + EMBER + " $list >/dev/null\n"
            + "after=$(vcli --json scope ls " + EMBER + " | tr -d ' \\n')\n"
            + check
            + "mods=$(vcli --json modules ls | tr -d ' \\n')\n"
            + "printf '%s' \"$mods\" | grep -q '\"PACKAGE\":\"" + EMBER + "\",\"UID\":[0-9]*,\"STATUS\":\"enabled\"'"
            + " || fail 'Vector did not turn Ember on.'\n"
            + "if " + enabledInVector(COLORCTS) + " || " + enabledInVector(MICTS) + "; then fail"
            + " 'Vector did not turn off ColorCTS/MiCTS.'; fi\n"
            + "echo ok\n",
        60);
    VectorCli.invalidate(root);
    return "Vector is set up for Ember.";
  }

  private static String stopGoogleApp() {
    return "am force-stop " + GSA + " 2>/dev/null || true\n";
  }

  /** Setup-checklist view of whether the hooks can run and have loaded. */
  public CheckResult hookStatus() throws Exception {
    return hookStatus(read());
  }

  static CheckResult hookStatus(Status s) {
    if ("enabled".equals(s.colorCtsModule))
      return CheckResult.missing(
          "ColorCTS is also enabled in Vector. Turn it off there and do a soft reboot so only"
              + " Ember hooks these apps.");
    if (s.emberModule == null)
      return s.ready.isEmpty()
          ? CheckResult.unknown("Couldn't ask Vector, and the hooks haven't logged this boot.")
          : CheckResult.met("Ready in: " + String.join(", ", s.ready) + ".");
    if (!s.emberModule.equals("enabled")) return CheckResult.missing("Ember is off in Vector.");
    List<String> missing = s.missingScope();
    if (!missing.isEmpty())
      return CheckResult.missing(
          "Tick these in Ember's scope in Vector, then do a soft reboot: "
              + String.join(", ", missing)
              + ".");
    // SystemUI and the launcher load hooks while Circle to Search or corner-swipe assistant is on.
    List<String> expected =
        (s.on(GoogleSettings.CTS) || s.on(GoogleSettings.CORNER_ASSIST))
            ? Arrays.asList("system", "systemui", "launcher")
            : Collections.singletonList("system");
    if (s.ready.containsAll(expected))
      return CheckResult.met("Hooks loaded since the last soft reboot.");
    if (s.scope == null)
      return CheckResult.unknown("Couldn't read Ember's scope from Vector.");
    return CheckResult.unknown(
        "Ember's scope is set, but the hooks haven't loaded yet. Do a soft reboot.");
  }
}
