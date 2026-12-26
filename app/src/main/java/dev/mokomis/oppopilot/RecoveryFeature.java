// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.pm.PackageInfo;
import android.os.Build;
import android.view.*;
import android.widget.*;
import dev.mokomis.oppopilot.core.*;
import java.util.*;

final class RecoveryFeature implements Feature {
  public String id() {
    return "recovery";
  }

  public String title() {
    return "Recovery";
  }

  public String description() {
    return "Backups, interrupted operations and a log of what Ember changed.";
  }

  public int icon() {
    return R.drawable.op_ic_feature_recovery;
  }

  public View createPage(Context c, FeatureHost h) {
    LinearLayout l = Views.page(c);
    Views.header(l, "Recovery", description(), null);
    Views.callout(
        l,
        Views.Tone.INFO,
        "Undo changes from each feature's own page",
        "Every fix has its own restore or uninstall action that puts back exactly what it"
            + " replaced. There is deliberately no reset-everything button, so root helpers that"
            + " Ember didn't install are never removed.");

    LinearLayout setup = Views.card(l);
    Views.title(setup, "Setup checklist");
    Views.body(
        setup,
        "Checks again that root, KernelSU and each feature's prerequisites are in place, with"
            + " directions for anything missing. Read-only.");
    Views.button(
        Views.actions(setup),
        "Run setup checklist",
        () -> {
          if (h instanceof MainActivity) ((MainActivity) h).showSetup();
        });

    LinearLayout diag = Views.card(l);
    Views.title(diag, "Diagnostics & Vector scope");
    Views.body(
        diag,
        "Builds a sanitized summary (firmware, root mode, Vector scopes, hook load status and"
            + " persist.ember.* switches — no tokens, ESN or accounts) for troubleshooting, or"
            + " syncs Ember's Vector scope across all installed target apps in one step.");
    TextView diagOutput = Views.output(diag, "Not collected yet.");
    String[] lastReport = {""};
    LinearLayout diagActions = Views.actions(diag);
    Views.button(
        diagActions,
        "Collect report",
        () ->
            h.load(
                "Collecting diagnostic report",
                () -> buildDiagnosticReport(c, h.root()),
                report -> {
                  lastReport[0] = report;
                  diagOutput.setText(report);
                }));
    Views.button(
        diagActions,
        "Copy report",
        () -> {
          if (lastReport[0].isEmpty()) {
            h.message("Tap Collect report first.");
            return;
          }
          ClipboardManager cm =
              (ClipboardManager) c.getSystemService(Context.CLIPBOARD_SERVICE);
          if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("Ember diagnostic report", lastReport[0]));
            h.message("Diagnostic report copied to clipboard.");
          }
        });
    Views.button(
        diagActions,
        "Sync Vector scopes…",
        () -> {
          Firmware.Variant variant = Firmware.variant(Build.MODEL);
          String scopeSummary =
              variant == Firmware.Variant.GLOBAL
                  ? "Turns Ember on in Vector and adds System Framework plus Netflix (if installed)"
                      + " to Ember's scope without removing other ticked apps."
                  : "Turns Ember on in Vector and adds System Framework, System UI, System Launcher"
                      + " plus installed Google, Netflix and Theme Store packages to Ember's scope"
                      + " without removing other ticked apps.";
          h.confirm(
              "Sync Ember's Vector scopes?",
              scopeSummary,
              "Sync",
              () ->
                  h.task(
                      "Syncing Vector scopes",
                      () -> VectorCli.syncInstalledScopes(h.root(), variant),
                      msg -> {
                        h.message(msg);
                        h.softRebootPending("Vector scopes");
                      }));
        });

    LinearLayout inspect = Views.card(l);
    Views.title(inspect, "Backups and interrupted operations");
    Views.body(
        inspect,
        "Lists Ember's saved originals and any marker left by an operation that didn't"
            + " finish, such as a driver change interrupted by a crash. Read-only.");
    TextView result = Views.output(inspect, "Not checked yet.");
    Views.button(
        Views.actions(inspect),
        "Check now",
        () ->
            h.task(
                "Checking backups",
                () ->
                    h.root()
                        .run(
                            Shell.guard()
                                + "echo 'Manager state:'\n"
                                + "if [ -d /data/adb/oppopilot ]; then ls -la /data/adb/oppopilot;"
                                + " fi\n"
                                + "echo '\n"
                                + "Known recovery markers:'\n"
                                + "for f in /data/adb/oppopilot/wifi/pending"
                                + " /data/adb/oppopilot/wifi/installing"
                                + " /data/adb/oppopilot/wifi/legacy-boot.sh"
                                + " /data/adb/oppopilot/fonts/boot-pending"
                                + " /data/adb/oppopilot/controller/legacy-boot.sh"
                                + " /data/adb/oppopilot/controller/original-config"
                                + " /data/oplus/multimedia/opd2515-audio-manager/original.xml; do\n"
                                + " [ ! -f \"$f\" ] || ls -l \"$f\"\n"
                                + "done\n"
                                + "echo '\n"
                                + "Root boot helpers (names only; not removed automatically):'\n"
                                + "ls /data/adb/service.d 2>/dev/null || true\n"
                                + "if [ -d /data/adb/post-fs-data.d ]; then echo '\n"
                                + "post-fs-data.d:'; ls /data/adb/post-fs-data.d 2>/dev/null || true; fi\n"),
                result::setText));
    Views.caption(
        inspect,
        "Found a pending or installing marker? Don't retry or clear it until you've compared the"
            + " retained backup with what is running now.");

    LinearLayout history = Views.card(l);
    Views.title(history, "Recent operations");
    Views.body(history, "Stored only on this tablet. Outputs and identifiers are not recorded.");
    String log =
        c.getSharedPreferences("operations", Context.MODE_PRIVATE).getString("history", "");
    if (log.trim().isEmpty()) Views.caption(history, "Nothing recorded yet.");
    int shown = 0;
    for (String line : log.split("\n")) {
      String[] part = line.split(" · ");
      if (part.length < 3 || shown++ >= 25) continue;
      boolean ok = part[2].trim().equals("completed");
      LinearLayout row = new LinearLayout(c);
      row.setOrientation(LinearLayout.VERTICAL);
      row.setPadding(0, Views.dp(c, 6), 0, Views.dp(c, 6));
      Views.statusRow(row, part[1], ok, ok ? "Done" : "Failed");
      Views.caption(row, part[0]);
      history.addView(row);
    }

    LinearLayout migration = Views.card(l);
    Views.title(migration, "Moving from the old helper apps");
    Views.body(
        migration,
        "Ember replaces Refresh Manager, Audio Manager, Wi-Fi 7 Toggle, GPU Clock Floor and"
            + " Rumblebridge. Keep the old apps installed until each replacement has been checked"
            + " after a reboot.\n\n"
            + "• Audio reuses the old manager's protected original, so restoring still works.\n"
            + "• Refresh rates reuse the old properties; known package-name collisions are refused.\n"
            + "• Wi-Fi and controller services only switch over when you install them, and their"
            + " previous startup scripts are kept.");

    LinearLayout reboot = Views.card(l);
    Views.title(reboot, "Reboot & root mode");
    LinearLayout rebootState = new LinearLayout(c);
    rebootState.setOrientation(LinearLayout.VERTICAL);
    Views.caption(rebootState, "Checking KernelSU root mode…");
    reboot.addView(rebootState);
    Views.callout(
        reboot,
        Views.Tone.WARNING,
        null,
        "Don't reboot right after a failed driver or Wi-Fi configuration change. Check backups"
            + " first.");
    LinearLayout rebootActions = Views.actions(reboot);
    SoftReboot.button(rebootActions, h, null);
    h.load(
        "Checking root mode",
        () -> RootMode.detect(h.root()),
        mode -> {
          rebootState.removeAllViews();
          Views.statusRow(
              rebootState,
              "Root mode",
              mode.mode == RootMode.Mode.UNKNOWN ? null : Boolean.TRUE,
              mode.label());
          Views.body(
              rebootState,
              mode.summary()
                  + "\n\nA KernelSU soft reboot restarts Android's apps and services while the"
                  + " kernel and root stay, which loads Vector hooks (display, Google, audio,"
                  + " stylus and Theme Store). Changes that depend on a kernel module or early"
                  + " boot (the Wi-Fi driver, 6 GHz capability, MMAP audio, cold-boot font)"
                  + " require a full reboot — offered below only when permanent root is"
                  + " confirmed.");
          SoftReboot.fullRebootButton(rebootActions, h, mode, null);
        });
    return Views.scroll(l);
  }

  private static String buildDiagnosticReport(Context c, RootExecutor root) throws Exception {
    String version = "unknown";
    try {
      PackageInfo pi = c.getPackageManager().getPackageInfo(c.getPackageName(), 0);
      version = pi.versionName + " (" + pi.getLongVersionCode() + ")";
    } catch (Exception ignored) {
    }
    RootMode.Info rootMode = RootMode.detect(root);
    VectorCli.invalidate(root);
    VectorCli.Snapshot vec = null;
    try {
      vec = VectorCli.prefetch(root);
    } catch (Exception ignored) {
    }
    String raw =
        root.run(
            Shell.guard()
                + "echo @@sys\n"
                + "echo \"rom=$(getprop ro.build.version.oplusrom)\"\n"
                + "echo \"build=$(getprop ro.build.display.id)\"\n"
                + "echo \"kernel=$(uname -r)\"\n"
                + "echo \"slot=$(getprop ro.boot.slot_suffix)\"\n"
                + "echo \"vbstate=$(getprop ro.boot.verifiedbootstate)\"\n"
                + "echo \"opdrr_count=$(getprop | grep -c '^\\[persist\\.opdrr\\.' || true)\"\n"
                + "echo \"font_status=$(cat /data/adb/oppopilot/fonts/status 2>/dev/null || echo stock)\"\n"
                + "echo \"font_boot=$([ -f /data/adb/oppopilot/fonts/boot-enabled ] && echo on || echo off)\"\n"
                + "echo \"font_pending=$([ -f /data/adb/oppopilot/fonts/boot-pending ] && echo yes || echo no)\"\n"
                + "echo @@props\n"
                + "getprop | grep '^\\[persist\\.ember\\.' | sort || true\n");
    Map<String, List<String>> sec = VectorCli.sections(raw);
    Map<String, String> sys = new LinkedHashMap<>();
    for (String line : sec.getOrDefault("sys", Collections.emptyList())) {
      int eq = line.indexOf('=');
      if (eq > 0) sys.put(line.substring(0, eq), line.substring(eq + 1));
    }
    String build = sys.getOrDefault("build", Build.DISPLAY);
    String kernel = sys.getOrDefault("kernel", System.getProperty("os.version", ""));
    StringBuilder out = new StringBuilder();
    out.append("Ember ").append(version).append('\n');
    out.append("Device: ")
        .append(Build.MODEL)
        .append(" | ColorOS ")
        .append(sys.getOrDefault("rom", "?"))
        .append(" | Android ")
        .append(Build.VERSION.RELEASE)
        .append(" (SDK ")
        .append(Build.VERSION.SDK_INT)
        .append(")\n");
    out.append("Build: ")
        .append(build)
        .append(" (tested=")
        .append(Firmware.testedBuild(build, kernel))
        .append(")\n");
    out.append("Kernel: ").append(kernel).append('\n');
    out.append("Slot: ")
        .append(sys.getOrDefault("slot", "?"))
        .append(" | VB: ")
        .append(sys.getOrDefault("vbstate", "?"))
        .append('\n');
    out.append("Root: ").append(rootMode.label()).append('\n');
    out.append("Refresh rules: ").append(sys.getOrDefault("opdrr_count", "0")).append('\n');
    out.append("Font: ")
        .append(sys.getOrDefault("font_status", "stock"))
        .append(" (cold-boot=")
        .append(sys.getOrDefault("font_boot", "off"))
        .append(", pending=")
        .append(sys.getOrDefault("font_pending", "no"))
        .append(")\n");
    if (vec == null || !vec.daemonPresent) {
      out.append("Vector: unavailable\n");
    } else {
      Set<String> scopes = vec.scopePackages();
      out.append("Vector Ember: ")
          .append(vec.emberModule() == null ? "unknown" : vec.emberModule())
          .append(" | scopes=")
          .append(scopes == null ? "unknown" : new TreeSet<>(scopes))
          .append('\n');
      out.append("Hooks loaded: ")
          .append("refresh=").append(vec.hasLog("Per-app refresh policy hook installed"))
          .append(", audio=").append(vec.hasLog("Ember audio hooks ready in system"))
          .append(", stylus=").append(vec.hasLog("Ember stylus hooks ready in system"))
          .append(", google_sys=").append(vec.hasLog("Google integrations ready in system"))
          .append(", themestore_sys=").append(vec.hasLog("ThemeStore: ready in system"))
          .append(", themestore_app=").append(vec.hasLog("ThemeStore: ready ("))
          .append('\n');
    }
    List<String> props = sec.getOrDefault("props", Collections.emptyList());
    out.append("Active persist.ember.* (").append(props.size()).append("):\n");
    for (String p : props) out.append("  ").append(p).append('\n');
    return out.toString().trim();
  }
}
