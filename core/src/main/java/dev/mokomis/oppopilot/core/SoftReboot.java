// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.core;

import android.widget.LinearLayout;

/**
 * KernelSU soft reboot: restarts Android's userspace (zygote, system_server and apps) without
 * restarting the kernel, so Vector's hooks load again while a temporary (non-persistent) root
 * stays in place. Ember never starts a full reboot: on a temporary root that would lose root
 * until it's obtained again. Soft reboots are only ever started by the user, after a
 * confirmation; settings that need one call {@link FeatureHost#softRebootPending}.
 */
public final class SoftReboot {
  private SoftReboot() {}

  /** Where to do it by hand when Ember can't. */
  public static final String MANUAL =
      "Open KernelSU and choose Reboot → Soft reboot. Don't use a full reboot: with a temporary"
          + " root it would lose root.";

  /** The command Ember runs; see {@link Shell#softReboot(String)}. */
  public static String script() {
    return Shell.softReboot(MANUAL);
  }

  /** Asks first, then starts a soft reboot. {@code why} says what it will apply, or null. */
  public static void offer(FeatureHost host, String why) {
    host.confirm(
        "Soft reboot now?",
        (why == null || why.isEmpty() ? "" : why + "\n\n")
            + "Android's apps and system services restart through KernelSU; the kernel and root"
            + " stay. Unsaved work in open apps is lost. This is not a full reboot.",
        "Soft reboot",
        () ->
            host.task(
                "Starting soft reboot",
                () -> host.root().run(script(), 20),
                r -> host.message("Soft reboot starting…")));
  }

  /** Adds a confirmed "Soft reboot…" button to an actions row. */
  public static void button(LinearLayout actions, FeatureHost host, String why) {
    Views.button(actions, "Soft reboot…", () -> offer(host, why));
  }

  /**
   * Asks first, then starts a full kernel reboot. Only permitted when {@code mode} explicitly
   * confirms permanent KernelSU root ({@code late_load: false}); refused otherwise so temporary
   * root users never lose root accidentally.
   */
  public static void offerFullReboot(FeatureHost host, RootMode.Info mode, String why) {
    if (mode == null || !mode.isPermanent()) {
      host.message("Full reboot is only offered when permanent KernelSU root is confirmed.");
      return;
    }
    host.confirm(
        "Full reboot now?",
        (why == null || why.isEmpty() ? "" : why + "\n\n")
            + "Restarts the kernel and Android ("
            + mode.label()
            + " keeps root across cold reboots). Useful after MMAP audio, 6 GHz Wi-Fi, or"
            + " cold-boot font changes. Unsaved work in open apps is lost.",
        "Full reboot",
        () ->
            host.task(
                "Starting full reboot",
                () -> host.root().run(Shell.fullReboot(), 20),
                r -> host.message("Full reboot starting…")));
  }

  /** Adds a "Full reboot…" button only when permanent root is confirmed. */
  public static void fullRebootButton(
      LinearLayout actions, FeatureHost host, RootMode.Info mode, String why) {
    if (mode != null && mode.isPermanent()) {
      Views.button(actions, "Full reboot…", () -> offerFullReboot(host, mode, why));
    }
  }
}
