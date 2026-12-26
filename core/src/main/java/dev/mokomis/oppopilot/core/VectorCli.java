// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.core;

import java.util.*;
import java.util.regex.*;

/**
 * Shared Vector CLI shell helper, {@code @@section} / {@code --json} parsers, and short-lived
 * snapshot cache so Dashboard, SetupChecklist and feature repositories do not spawn duplicate
 * {@code app_process} VectorCli JVMs back-to-back.
 *
 * <p>Always invokes Vector's daemon directly from {@code /data/adb/modules/zygisk_vector/daemon.apk}
 * rather than {@code /data/local/tmp}.
 */
public final class VectorCli {
  private VectorCli() {}

  public static final String EMBER = "dev.mokomis.oppopilot";
  private static final long CACHE_TTL_MS = 5_000L;

  /** Core system processes always included when syncing Ember's full Vector scope (CN). */
  public static final String[] CORE_SCOPES = {
    "system", "com.android.systemui", "com.android.launcher"
  };

  /** Core system processes for Global ROM (only system_server hooks apply). */
  public static final String[] GLOBAL_CORE_SCOPES = {"system"};

  /** Optional user/vendor apps added to Ember's Vector scope when installed (CN). */
  public static final String[] OPTIONAL_SCOPES = {
    "com.google.android.googlequicksearchbox",
    "com.netflix.mediaclient",
    "com.heytap.themestore"
  };

  /** Optional user/vendor apps for Global ROM. */
  public static final String[] GLOBAL_OPTIONAL_SCOPES = {"com.netflix.mediaclient"};

  public static String[] coreScopes(Firmware.Variant variant) {
    return variant == Firmware.Variant.GLOBAL ? GLOBAL_CORE_SCOPES : CORE_SCOPES;
  }

  public static String[] optionalScopes(Firmware.Variant variant) {
    return variant == Firmware.Variant.GLOBAL ? GLOBAL_OPTIONAL_SCOPES : OPTIONAL_SCOPES;
  }

  /** Shell snippet defining {@code APK} and {@code vcli()}. */
  public static final String SHELL_HELPER =
      "APK=/data/adb/modules/zygisk_vector/daemon.apk\n"
          + "vcli() { [ -f \"$APK\" ] || return 0; /system/bin/app_process"
          + " -Djava.class.path=\"$APK\" /system/bin --nice-name=VectorCli"
          + " org.matrix.vector.daemon.Cli \"$@\" 2>/dev/null || true; }\n";

  /** Read-only snapshot of Vector's module list, Ember's scope and boot-session module log. */
  public static final class Snapshot {
    /** PACKAGE -> STATUS ("enabled"/"disabled"), or null if Vector couldn't be queried. */
    public final Map<String, String> modules;

    /** APP_PACKAGE -> USER_ID for Ember's scope, or null if unreadable. */
    public final Map<String, String> scope;

    /** Raw lines from {@code vcli log cat}. */
    public final List<String> logLines;

    /** True when Vector's daemon APK was present and queried. */
    public final boolean daemonPresent;

    Snapshot(
        boolean daemonPresent,
        Map<String, String> modules,
        Map<String, String> scope,
        List<String> logLines) {
      this.daemonPresent = daemonPresent;
      this.modules = modules == null ? null : Collections.unmodifiableMap(new HashMap<>(modules));
      this.scope = scope == null ? null : Collections.unmodifiableMap(new HashMap<>(scope));
      this.logLines = Collections.unmodifiableList(new ArrayList<>(logLines));
    }

    public String moduleState(String pkg) {
      return modules == null ? null : modules.getOrDefault(pkg, "absent");
    }

    public String emberModule() {
      return moduleState(EMBER);
    }

    public Boolean inScope(String pkg) {
      return scope == null ? null : scope.containsKey(pkg);
    }

    public Set<String> scopePackages() {
      return scope == null ? null : Collections.unmodifiableSet(scope.keySet());
    }

    public boolean hasLog(String needle) {
      for (String line : logLines) if (line.contains(needle)) return true;
      return false;
    }

    /** Returns up to {@code max} trailing log lines containing {@code needle}. */
    public List<String> tailLogContaining(String needle, int max) {
      List<String> all = new ArrayList<>();
      for (String line : logLines) {
        if (line.contains(needle)) all.add(line);
      }
      if (all.size() <= max) return all;
      return all.subList(all.size() - max, all.size());
    }

    /** Returns up to {@code max} trailing log lines matching {@code pattern}. */
    public List<String> tailLogMatching(Pattern pattern, int max) {
      List<String> all = new ArrayList<>();
      for (String line : logLines) {
        if (pattern.matcher(line).find()) all.add(line);
      }
      if (all.size() <= max) return all;
      return all.subList(all.size() - max, all.size());
    }
  }

  private static final class CacheEntry {
    final Snapshot snapshot;
    final long timestampMs;

    CacheEntry(Snapshot snapshot, long timestampMs) {
      this.snapshot = snapshot;
      this.timestampMs = timestampMs;
    }
  }

  private static final Map<RootExecutor, CacheEntry> CACHE = new WeakHashMap<>();

  /** Returns a fresh cached snapshot for {@code root}, or null if none / expired. */
  public static Snapshot cached(RootExecutor root) {
    if (root == null) return null;
    synchronized (CACHE) {
      CacheEntry entry = CACHE.get(root);
      if (entry == null) return null;
      if (System.currentTimeMillis() - entry.timestampMs > CACHE_TTL_MS) {
        CACHE.remove(root);
        return null;
      }
      return entry.snapshot;
    }
  }

  /** Clears any cached Vector snapshot for {@code root}. Call on manual refresh or Vector writes. */
  public static void invalidate(RootExecutor root) {
    if (root == null) return;
    synchronized (CACHE) {
      CACHE.remove(root);
    }
  }

  /**
   * Ensures a fresh Vector snapshot is cached for {@code root} using a single root shell call.
   * Subsequent repository reads within {@link #CACHE_TTL_MS} reuse it without spawning more
   * {@code app_process} VectorCli processes.
   */
  public static Snapshot prefetch(RootExecutor root) throws Exception {
    Snapshot existing = cached(root);
    if (existing != null) return existing;
    String out =
        root.run(
            Shell.guard()
                + SHELL_HELPER
                + "echo @@present\n"
                + "[ -f \"$APK\" ] && echo yes || echo no\n"
                + "if [ -f \"$APK\" ]; then\n"
                + "  echo @@modules\n"
                + "  vcli --json modules ls\n"
                + "  echo @@scope\n"
                + "  vcli --json scope ls "
                + EMBER
                + "\n"
                + "  echo @@log\n"
                + "  vcli log cat || true\n"
                + "fi\n");
    Snapshot snap = parseSnapshot(out);
    synchronized (CACHE) {
      CACHE.put(root, new CacheEntry(snap, System.currentTimeMillis()));
    }
    return snap;
  }

  public static Snapshot parseSnapshot(String out) {
    Map<String, List<String>> s = sections(out);
    boolean present = "yes".equals(first(s, "present", "no"));
    Map<String, String> modules = listing(s.get("modules"), "PACKAGE", "STATUS");
    Map<String, String> scope = listing(s.get("scope"), "APP_PACKAGE", "USER_ID");
    List<String> logLines = s.getOrDefault("log", Collections.emptyList());
    return new Snapshot(present, modules, scope, logLines);
  }

  /**
   * Builds a shell snippet (assuming {@link #SHELL_HELPER} is already in scope) that enables Ember
   * in Vector, appends {@code packages} (user 0) to Ember's existing scope without removing other
   * ticked apps, and verifies readback for every requested package and Ember's enabled status.
   */
  public static String addScopeScript(String... packages) {
    if (packages == null || packages.length == 0)
      throw new IllegalArgumentException("At least one package is required");
    StringBuilder args = new StringBuilder();
    for (String pkg : packages) {
      if (!"system".equals(pkg)) Shell.packageName(pkg);
      args.append(' ').append(pkg).append("/0");
    }
    StringBuilder s =
        new StringBuilder()
            .append("[ -f \"$APK\" ] || fail 'Vector is not installed.'\n")
            .append("vcli modules enable ")
            .append(EMBER)
            .append(" >/dev/null\n")
            .append(
                "cur=$(vcli --json scope ls "
                    + EMBER
                    + " | tr -d ' \\n' | grep -oE"
                    + " '\"APP_PACKAGE\":\"[A-Za-z0-9._]+\",\"USER_ID\":[0-9]+' | sed -E"
                    + " 's/\"APP_PACKAGE\":\"([^\"]+)\",\"USER_ID\":([0-9]+)/\\1\\/\\2/' || true)\n")
            .append("list=$(printf '%s\\n' $cur")
            .append(args)
            .append(" | sort -u | tr '\\n' ' ')\n")
            .append("vcli scope set ")
            .append(EMBER)
            .append(" $list >/dev/null\n")
            .append("after=$(vcli --json scope ls ")
            .append(EMBER)
            .append(" | tr -d ' \\n')\n");
    for (String pkg : packages) {
      s.append("printf '%s' \"$after\" | grep -q '\"APP_PACKAGE\":\"")
          .append(pkg)
          .append("\"' || fail 'Vector did not save ")
          .append(pkg)
          .append(" in Ember'\"'\"'s scope.'\n");
    }
    s.append("mods=$(vcli --json modules ls | tr -d ' \\n')\n")
        .append("printf '%s' \"$mods\" | grep -q '\"PACKAGE\":\"")
        .append(EMBER)
        .append("\",\"UID\":[0-9]*,\"STATUS\":\"enabled\"' || fail 'Vector did not turn Ember on.'\n");
    return s.toString();
  }

  /**
   * Shell snippet (assuming {@link #SHELL_HELPER} is in scope) that enables Ember in Vector and
   * adds all core scopes plus every installed optional app (Google, Netflix, Theme Store) without
   * removing any other apps already ticked in Ember's scope.
   */
  public static String syncInstalledScopesScript() {
    return syncInstalledScopesScript(Firmware.Variant.CN);
  }

  public static String syncInstalledScopesScript(Firmware.Variant variant) {
    String[] cores = coreScopes(variant);
    String[] optionals = optionalScopes(variant);
    StringBuilder s =
        new StringBuilder()
            .append("[ -f \"$APK\" ] || fail 'Vector is not installed.'\n")
            .append("vcli modules enable ")
            .append(EMBER)
            .append(" >/dev/null\n")
            .append(
                "cur=$(vcli --json scope ls "
                    + EMBER
                    + " | tr -d ' \\n' | grep -oE"
                    + " '\"APP_PACKAGE\":\"[A-Za-z0-9._]+\",\"USER_ID\":[0-9]+' | sed -E"
                    + " 's/\"APP_PACKAGE\":\"([^\"]+)\",\"USER_ID\":([0-9]+)/\\1\\/\\2/' || true)\n")
            .append("add='");
    for (int i = 0; i < cores.length; i++) {
      if (i > 0) s.append(' ');
      s.append(cores[i]).append("/0");
    }
    s.append("'\n");
    for (String pkg : optionals) {
      s.append("if pm list packages ")
          .append(pkg)
          .append(" | grep -qx 'package:")
          .append(pkg)
          .append("'; then add=\"$add ")
          .append(pkg)
          .append("/0\"; fi\n");
    }
    s.append("list=$(printf '%s\\n' $cur $add | sort -u | tr '\\n' ' ')\n")
        .append("vcli scope set ")
        .append(EMBER)
        .append(" $list >/dev/null\n")
        .append("after=$(vcli --json scope ls ")
        .append(EMBER)
        .append(" | tr -d ' \\n')\n")
        .append("printf '%s' \"$after\" | grep -q '\"APP_PACKAGE\":\"system\"' || fail 'Vector did not save Ember'\"'\"'s scope.'\n")
        .append("mods=$(vcli --json modules ls | tr -d ' \\n')\n")
        .append("printf '%s' \"$mods\" | grep -q '\"PACKAGE\":\"")
        .append(EMBER)
        .append("\",\"UID\":[0-9]*,\"STATUS\":\"enabled\"' || fail 'Vector did not turn Ember on.'\n")
        .append("echo \"$list\"\n");
    return s.toString();
  }

  /** Enables Ember in Vector and syncs core + installed optional scopes, preserving others. */
  public static String syncInstalledScopes(RootExecutor root) throws Exception {
    return syncInstalledScopes(root, Firmware.Variant.CN);
  }

  public static String syncInstalledScopes(RootExecutor root, Firmware.Variant variant)
      throws Exception {
    String out =
        root.run(
            Shell.guard()
                + Shell.lock("vector")
                + SHELL_HELPER
                + syncInstalledScopesScript(variant),
            60);
    invalidate(root);
    return "Vector scopes synced (" + out.trim() + "). Soft reboot to apply system hooks.";
  }

  /** Splits output marked with {@code @@name} section headers into trimmed non-empty lines. */
  public static Map<String, List<String>> sections(String out) {
    Map<String, List<String>> sections = new HashMap<>();
    if (out == null) return sections;
    List<String> current = null;
    for (String line : out.split("\n")) {
      line = line.trim();
      if (line.startsWith("@@")) sections.put(line.substring(2), current = new ArrayList<>());
      else if (current != null && !line.isEmpty()) current.add(line);
    }
    return sections;
  }

  /** First line of section {@code key}, or {@code def} when absent/empty. */
  public static String first(Map<String, List<String>> s, String key, String def) {
    List<String> v = s.get(key);
    return v == null || v.isEmpty() ? def : v.get(0);
  }

  /**
   * Parses a {@code vcli --json} listing into key-field -> value-field. Returns null unless the
   * JSON reports {@code "success": true}, so an error message is never read as an empty list.
   */
  public static Map<String, String> listing(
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
        Pattern.compile(
                "\"" + Pattern.quote(name) + "\"\\s*:\\s*(?:\"([^\"]*)\"|([^,}\\s]+))")
            .matcher(object);
    return !m.find() ? null : m.group(1) != null ? m.group(1) : m.group(2);
  }
}
