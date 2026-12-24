// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot;

import android.content.Context;
import android.view.*;
import android.widget.*;
import dev.mokomis.oppopilot.core.*;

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
}
