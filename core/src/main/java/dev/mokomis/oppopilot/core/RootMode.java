// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.core;

import java.util.*;

/**
 * Detects whether KernelSU is running in permanent mode (boot/init_boot patched, {@code
 * late_load: false}) or temporary late-load mode ({@code late_load: true}, e.g. Shark-en).
 *
 * <p>Fails safe to {@link Mode#UNKNOWN} (treated conservatively like temporary root) whenever
 * {@code ksud debug info} cannot be read or does not explicitly report {@code late_load: false}.
 */
public final class RootMode {
  private RootMode() {}

  public enum Mode {
    PERMANENT,
    TEMPORARY,
    UNKNOWN
  }

  public static final class Info {
    public static final Info UNKNOWN = new Info(Mode.UNKNOWN, "");

    public final Mode mode;
    public final String runtimeMode;

    public Info(Mode mode, String runtimeMode) {
      this.mode = mode;
      this.runtimeMode = runtimeMode == null ? "" : runtimeMode;
    }

    public boolean isPermanent() {
      return mode == Mode.PERMANENT;
    }

    public boolean isTemporary() {
      return mode == Mode.TEMPORARY;
    }

    public String label() {
      switch (mode) {
        case PERMANENT:
          return runtimeMode.isEmpty()
              ? "Permanent KernelSU"
              : "Permanent KernelSU (" + runtimeMode + ")";
        case TEMPORARY:
          return "Temporary KernelSU (late-load)";
        default:
          return "KernelSU (mode unknown)";
      }
    }

    public String summary() {
      switch (mode) {
        case PERMANENT:
          return label()
              + " — root survives cold reboots. Soft reboot is fastest for Vector hooks; full"
              + " reboot is also safe when needed (e.g. MMAP audio or 6 GHz).";
        case TEMPORARY:
          return label()
              + " — a cold reboot loses root until you re-root. Use soft reboot only.";
        default:
          return "Could not determine whether root is permanent or temporary; treating as"
              + " temporary for safety (soft reboot only).";
      }
    }
  }

  private static final Map<RootExecutor, Info> CACHE = new WeakHashMap<>();

  /** Pure parser for {@code /data/adb/ksud debug info} output. */
  public static Info parse(String ksudDebugInfo) {
    if (ksudDebugInfo == null || ksudDebugInfo.trim().isEmpty()) return Info.UNKNOWN;
    Boolean lateLoad = null;
    String runtimeMode = "";
    for (String rawLine : ksudDebugInfo.split("\n")) {
      String line = rawLine.trim();
      int colon = line.indexOf(':');
      if (colon <= 0) continue;
      String key = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
      String val = line.substring(colon + 1).trim();
      if ("late_load".equals(key)) {
        if ("true".equalsIgnoreCase(val)) lateLoad = Boolean.TRUE;
        else if ("false".equalsIgnoreCase(val)) lateLoad = Boolean.FALSE;
      } else if ("runtime_mode".equals(key)) {
        runtimeMode = val;
      }
    }
    if (Boolean.FALSE.equals(lateLoad)) return new Info(Mode.PERMANENT, runtimeMode);
    if (Boolean.TRUE.equals(lateLoad)) return new Info(Mode.TEMPORARY, runtimeMode);
    return Info.UNKNOWN;
  }

  /** Returns the cached root mode for {@code root}, or {@link Info#UNKNOWN} if not yet detected. */
  public static Info cached(RootExecutor root) {
    if (root == null) return Info.UNKNOWN;
    synchronized (CACHE) {
      Info info = CACHE.get(root);
      return info == null ? Info.UNKNOWN : info;
    }
  }

  /**
   * Read-only detection via {@code ksud debug info}, cached for the session once a definitive
   * mode is observed (root mode cannot change without a kernel reboot).
   */
  public static Info detect(RootExecutor root) {
    if (root == null) return Info.UNKNOWN;
    synchronized (CACHE) {
      Info existing = CACHE.get(root);
      if (existing != null && existing.mode != Mode.UNKNOWN) return existing;
    }
    try {
      String out =
          root.run(
              Shell.guard()
                  + "for K in /data/adb/ksud /data/adb/ksu/bin/ksud; do\n"
                  + "  if [ -x \"$K\" ]; then \"$K\" debug info 2>/dev/null || true; break; fi\n"
                  + "done\n",
              15);
      Info info = parse(out);
      if (info.mode != Mode.UNKNOWN) {
        synchronized (CACHE) {
          CACHE.put(root, info);
        }
      }
      return info;
    } catch (Exception e) {
      return Info.UNKNOWN;
    }
  }
}
