// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.themestore;

import dev.mokomis.oppopilot.core.*;
import java.util.*;
import java.util.regex.*;

/**
 * Reads and writes Theme Store hook settings ({@code persist.ember.themestore.*}) and manages
 * Ember's Vector scope for {@code com.heytap.themestore}. Every write is read back and rolled back
 * if the readback differs.
 */
public final class ThemeStoreRepository {
  static final String EMBER = "dev.mokomis.oppopilot";
  static final String THEMESTORE = ThemeStoreSettings.PACKAGE;

  private static final String VECTOR_CLI =
      "APK=/data/adb/modules/zygisk_vector/daemon.apk\n"
          + "vcli() { [ -f \"$APK\" ] || return 0; /system/bin/app_process"
          + " -Djava.class.path=\"$APK\" /system/bin --nice-name=VectorCli"
          + " org.matrix.vector.daemon.Cli \"$@\" 2>/dev/null || true; }\n";

  private final RootExecutor root;

  public ThemeStoreRepository(RootExecutor root) {
    this.root = root;
  }

  /** Read-only snapshot of saved settings, app state, Vector scope and hook log evidence. */
  public static final class Status {
    public final Map<String, String> raw;
    public final Map<String, Integer> values;

    /** {@code "enabled"}, {@code "disabled"}, or {@code "absent"}. */
    public final String themeStoreApp;

    /** Vector's state for Ember ({@code "enabled"}, {@code "disabled"}, {@code "absent"}), or null. */
    public final String emberModule;

    /** Whether {@code com.heytap.themestore} is in Ember's Vector scope, or null when unreadable. */
    public final Boolean inVectorScope;

    /** Latest {@code ThemeStore:} line from Vector's log, or empty. */
    public final String lastHookLine;

    /** Recent {@code ThemeStore:} lines from Vector's log. */
    public final List<String> hookLines;

    Status(
        Map<String, String> raw,
        String themeStoreApp,
        String emberModule,
        Boolean inVectorScope,
        List<String> hookLines) {
      this.raw = raw;
      this.values = ThemeStoreSettings.effective(raw);
      this.themeStoreApp = themeStoreApp;
      this.emberModule = emberModule;
      this.inVectorScope = inVectorScope;
      this.hookLines = Collections.unmodifiableList(new ArrayList<>(hookLines));
      this.lastHookLine = hookLines.isEmpty() ? "" : hookLines.get(hookLines.size() - 1);
    }

    public boolean on(String key) {
      return values.get(key) == 1;
    }

    public boolean anyOn() {
      for (String key : ThemeStoreSettings.KEYS) if (on(key)) return true;
      return false;
    }

    public boolean appEnabled() {
      return "enabled".equals(themeStoreApp);
    }

    public boolean vectorReady() {
      return "enabled".equals(emberModule) && Boolean.TRUE.equals(inVectorScope);
    }

    public boolean vectorNeedsSetup() {
      return (emberModule != null && !"enabled".equals(emberModule))
          || Boolean.FALSE.equals(inVectorScope);
    }

    public boolean appHookReadyLogged() {
      for (int i = hookLines.size() - 1; i >= 0; i--) {
        if (hookLines.get(i).contains("ThemeStore: ready (")) return true;
      }
      return false;
    }

    public boolean systemHookReadyLogged() {
      for (int i = hookLines.size() - 1; i >= 0; i--) {
        if (hookLines.get(i).contains("ThemeStore: ready in system")) return true;
      }
      return false;
    }

    public String lastAppHookLine() {
      for (int i = hookLines.size() - 1; i >= 0; i--) {
        if (hookLines.get(i).contains("ThemeStore: ready (")) return hookLines.get(i);
      }
      return "";
    }

    public boolean hookReadyLogged() {
      return appHookReadyLogged();
    }
  }

  public Status read() throws Exception {
    return parse(
        root.run(
            Shell.guard()
                + VECTOR_CLI
                + "echo @@props\n"
                + "getprop | grep '^\\["
                + ThemeStoreSettings.PREFIX.replace(".", "\\.")
                + "' || true\n"
                + "echo @@app\n"
                + "if pm list packages -e "
                + THEMESTORE
                + " | grep -qx 'package:"
                + THEMESTORE
                + "'; then echo enabled; elif pm list packages "
                + THEMESTORE
                + " | grep -qx 'package:"
                + THEMESTORE
                + "'; then echo disabled; else echo absent; fi\n"
                + "echo @@modules\n"
                + "vcli --json modules ls\n"
                + "echo @@scope\n"
                + "vcli --json scope ls "
                + EMBER
                + "\n"
                + "echo @@log\n"
                + "vcli log cat | grep -F 'ThemeStore:' | tail -n 10 || true\n"));
  }

  static Status parse(String out) {
    Map<String, List<String>> s = sections(out);
    Map<String, String> raw =
        ThemeStoreSettings.parseGetprop(String.join("\n", s.getOrDefault("props", List.of())));
    String app = first(s, "app", "absent");
    Map<String, String> modules = listing(s.get("modules"), "PACKAGE", "STATUS");
    Map<String, String> scope = listing(s.get("scope"), "APP_PACKAGE", "USER_ID");
    String ember = modules == null ? null : modules.getOrDefault(EMBER, "absent");
    Boolean inScope = scope == null ? null : scope.containsKey(THEMESTORE);
    List<String> hooks = new ArrayList<>();
    for (String line : s.getOrDefault("log", List.of())) {
      int idx = line.indexOf("ThemeStore:");
      if (idx >= 0) hooks.add(line.substring(idx).trim());
    }
    return new Status(raw, app, ember, inScope, hooks);
  }

  /**
   * Saves one Theme Store switch with readback and rollback on mismatch. Turning a switch on
   * force-stops Theme Store so the hook installs on its next launch; turning it off applies live.
   */
  public String set(String key, int value) throws Exception {
    ThemeStoreSettings.check(key, value);
    StringBuilder script =
        new StringBuilder(Shell.guard())
            .append(Shell.lock("themestore"))
            .append("K=")
            .append(key)
            .append("\nV=")
            .append(value)
            .append("\nold=$(getprop \"$K\")\n")
            .append("setprop \"$K\" \"$V\"\n")
            .append(
                "[ \"$(getprop \"$K\")\" = \"$V\" ] || { setprop \"$K\" \"$old\"; fail 'The"
                    + " setting did not save; nothing was changed.'; }\n");
    if (value == 1) {
      script.append("am force-stop ").append(THEMESTORE).append(" 2>/dev/null || true\n");
    }
    script.append("echo saved\n");
    root.run(script.toString());
    return value == 1
        ? "Saved and stopped Theme Store. Open Theme Store to load the hook."
        : "Turned off.";
  }

  /** Clears every Theme Store setting with rollback if any readback fails. */
  public String resetAll() throws Exception {
    StringBuilder script =
        new StringBuilder(Shell.guard()).append(Shell.lock("themestore"));
    StringBuilder rollback = new StringBuilder();
    for (String key : ThemeStoreSettings.KEYS) {
      String var = "old_" + key.substring(ThemeStoreSettings.PREFIX.length());
      script.append(var).append("=$(getprop ").append(key).append(")\n");
      rollback.append("setprop ").append(key).append(" \"$").append(var).append("\"; ");
    }
    script.append("undo() { ").append(rollback).append("}\n");
    for (String key : ThemeStoreSettings.KEYS) {
      script
          .append("setprop ")
          .append(key)
          .append(" ''\n[ -z \"$(getprop ")
          .append(key)
          .append(")\" ] || { undo; fail 'Could not clear ")
          .append(key)
          .append("'; }\n");
    }
    script.append("echo reset\n");
    root.run(script.toString());
    return "All Theme Store switches turned off.";
  }

  /**
   * Enables Ember in Vector, adds {@code com.heytap.themestore/0} to Ember's existing scope
   * without removing existing entries, verifies readback, and stops Theme Store so hooks load on
   * its next launch.
   */
  public String setUpVector() throws Exception {
    root.run(
        Shell.guard()
            + Shell.lock("themestore")
            + VECTOR_CLI
            + "[ -f \"$APK\" ] || fail 'Vector is not installed.'\n"
            + "pm list packages "
            + THEMESTORE
            + " | grep -qx 'package:"
            + THEMESTORE
            + "' || fail 'Theme Store is not installed.'\n"
            + "vcli modules enable "
            + EMBER
            + " >/dev/null\n"
            + "cur=$(vcli --json scope ls "
            + EMBER
            + " | tr -d ' \\n' | grep -oE"
            + " '\"APP_PACKAGE\":\"[A-Za-z0-9._]+\",\"USER_ID\":[0-9]+' | sed -E"
            + " 's/\"APP_PACKAGE\":\"([^\"]+)\",\"USER_ID\":([0-9]+)/\\1\\/\\2/' || true)\n"
            + "list=$(printf '%s\\n' $cur "
            + THEMESTORE
            + "/0 | sort -u | tr '\\n' ' ')\n"
            + "vcli scope set "
            + EMBER
            + " $list >/dev/null\n"
            + "after=$(vcli --json scope ls "
            + EMBER
            + " | tr -d ' \\n')\n"
            + "printf '%s' \"$after\" | grep -q '\"APP_PACKAGE\":\""
            + THEMESTORE
            + "\"' || fail 'Vector did not save Theme Store in Ember'\"'\"'s scope.'\n"
            + "mods=$(vcli --json modules ls | tr -d ' \\n')\n"
            + "printf '%s' \"$mods\" | grep -q '\"PACKAGE\":\""
            + EMBER
            + "\",\"UID\":[0-9]*,\"STATUS\":\"enabled\"' || fail 'Vector did not turn Ember on.'\n"
            + "am force-stop "
            + THEMESTORE
            + " 2>/dev/null || true\n"
            + "echo ok\n",
        60);
    return "Theme Store added to Ember's Vector scope and stopped. Open Theme Store to load hooks.";
  }

  /** Setup-checklist view of whether Theme Store hooks can run and have loaded. */
  public CheckResult hookStatus() throws Exception {
    return hookStatus(read());
  }

  static CheckResult hookStatus(Status s) {
    if ("absent".equals(s.themeStoreApp)) {
      return CheckResult.missing("Theme Store (" + THEMESTORE + ") isn't installed.");
    }
    if ("disabled".equals(s.themeStoreApp)) {
      return CheckResult.missing("Theme Store (" + THEMESTORE + ") is disabled.");
    }
    if (s.emberModule == null) {
      return s.appHookReadyLogged()
          ? CheckResult.met(s.lastAppHookLine())
          : CheckResult.unknown("Couldn't ask Vector, and the Theme Store hooks haven't logged.");
    }
    if (!"enabled".equals(s.emberModule)) {
      return CheckResult.missing("Ember is off in Vector.");
    }
    if (s.inVectorScope == null) {
      return CheckResult.unknown("Couldn't read Ember's scope from Vector.");
    }
    if (!s.inVectorScope) {
      return CheckResult.missing(
          "Add Theme Store (" + THEMESTORE + ") to Ember's scope in Vector.");
    }
    if (s.appHookReadyLogged()) {
      return CheckResult.met(s.lastAppHookLine());
    }
    if (!s.anyOn()) {
      return CheckResult.met(
          "Theme Store is in Ember's scope. Turn on a switch and open Theme Store to load hooks.");
    }
    return CheckResult.unknown(
        "Scope is set, but Theme Store hooks haven't logged yet. Open Theme Store to load them.");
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

  private static Map<String, String> listing(
      List<String> lines, String keyField, String valueField) {
    if (lines == null) return null;
    String json = String.join("\n", lines);
    if (!Pattern.compile("\"success\"\\s*:\\s*true").matcher(json).find()) return null;
    Map<String, String> rows = new HashMap<>();
    Matcher entry = Pattern.compile("\\{[^{}]*\\}").matcher(json);
    while (entry.find()) {
      String key = field(entry.group(), keyField), value = field(entry.group(), valueField);
      if (key != null && value != null) rows.put(key, value);
    }
    return rows;
  }

  private static String field(String object, String name) {
    Matcher m =
        Pattern.compile("\"" + Pattern.quote(name) + "\"\\s*:\\s*(?:\"([^\"]*)\"|([^,}\\s]+))")
            .matcher(object);
    return !m.find() ? null : m.group(1) != null ? m.group(1) : m.group(2);
  }
}
