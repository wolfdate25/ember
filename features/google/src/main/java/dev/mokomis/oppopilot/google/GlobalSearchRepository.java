// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.google;

import dev.mokomis.oppopilot.core.*;
import java.util.*;

/** Reads and writes the ColorOS Global Search redirect target via root. */
public final class GlobalSearchRepository {
  private final RootExecutor root;

  public GlobalSearchRepository(RootExecutor root) {
    this.root = root;
  }

  public static final class Status {
    public final String targetPkg;
    public final Set<String> installedCandidates;
    public final boolean hookLogged;

    Status(String targetPkg, Set<String> installedCandidates, boolean hookLogged) {
      this.targetPkg = targetPkg;
      this.installedCandidates = installedCandidates;
      this.hookLogged = hookLogged;
    }

    public boolean enabled() {
      return !targetPkg.isEmpty();
    }
  }

  public Status read() throws Exception {
    VectorCli.Snapshot snap = VectorCli.cached(root);
    StringBuilder s =
        new StringBuilder(Shell.guard())
            .append("echo @@prop\ngetprop ")
            .append(GlobalSearchSettings.PROP)
            .append("\necho @@installed\n");
    for (GlobalSearchSettings.Candidate c : GlobalSearchSettings.CANDIDATES) {
      s.append("pm list packages ")
          .append(c.pkg)
          .append(" | grep -qx 'package:")
          .append(c.pkg)
          .append("' && echo '")
          .append(c.pkg)
          .append("' || true\n");
    }
    if (snap != null) {
      Map<String, List<String>> sec = VectorCli.sections(root.run(s.toString()));
      String target = GlobalSearchSettings.normalize(VectorCli.first(sec, "prop", ""));
      Set<String> installed =
          new LinkedHashSet<>(sec.getOrDefault("installed", Collections.emptyList()));
      return new Status(target, installed, snap.hasLog("Global search hooks installed"));
    }
    s.append(VectorCli.SHELL_HELPER)
        .append("echo @@log\n")
        .append("vcli log cat | grep -F 'Global search hooks installed' | tail -n 1 || true\n");
    return parse(root.run(s.toString()));
  }

  static Status parse(String out) {
    Map<String, List<String>> sec = VectorCli.sections(out);
    String target = GlobalSearchSettings.normalize(VectorCli.first(sec, "prop", ""));
    Set<String> installed = new LinkedHashSet<>(sec.getOrDefault("installed", Collections.emptyList()));
    boolean logged = !sec.getOrDefault("log", Collections.emptyList()).isEmpty();
    return new Status(target, installed, logged);
  }

  /**
   * Saves the redirect target package (empty string turns redirect off), reads it back, rolls back
   * on mismatch, and restarts {@code com.android.launcher} if needed so hooks are active.
   */
  public String setTarget(String pkg) throws Exception {
    String norm = pkg == null ? "" : pkg.trim();
    GlobalSearchSettings.check(norm);
    StringBuilder s =
        new StringBuilder(Shell.guard())
            .append(Shell.lock("google"));
    if (!norm.isEmpty()) {
      s.append("pm list packages ")
          .append(norm)
          .append(" | grep -qx 'package:")
          .append(norm)
          .append("' || fail 'Selected search app is not installed.'\n");
    }
    s.append("K=")
        .append(GlobalSearchSettings.PROP)
        .append("\nold=$(getprop \"$K\")\n")
        .append("setprop \"$K\" ")
        .append(Shell.quote(norm))
        .append("\n[ \"$(getprop \"$K\")\" = ")
        .append(Shell.quote(norm))
        .append(" ] || { setprop \"$K\" \"$old\"; fail 'Could not save Global Search redirect.'; }\n")
        .append("am force-stop com.android.launcher 2>/dev/null || true\n")
        .append("echo saved\n");
    root.run(s.toString());
    return norm.isEmpty()
        ? "Global Search redirect turned off."
        : "Global Search now redirects to " + GlobalSearchSettings.labelFor(norm) + ".";
  }
}
