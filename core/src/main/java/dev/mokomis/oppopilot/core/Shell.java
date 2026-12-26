// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.core;

import java.io.*;
import java.security.MessageDigest;
import java.util.Base64;

public final class Shell {
  private Shell() {}

  public static String quote(String value) {
    return "'" + value.replace("'", "'\\''") + "'";
  }

  public static String hash(byte[] bytes) throws Exception {
    StringBuilder out = new StringBuilder();
    for (byte b : MessageDigest.getInstance("SHA-256").digest(bytes))
      out.append(String.format("%02x", b & 255));
    return out.toString();
  }

  public static String stage(String path, byte[] bytes) throws Exception {
    return "base64 -d > "
        + quote(path)
        + " <<'OPPOPILOT_BYTES'\n"
        + Base64.getEncoder().encodeToString(bytes)
        + "\nOPPOPILOT_BYTES\n"
        + "[ \"$(sha256sum "
        + quote(path)
        + " | cut -d' ' -f1)\" = "
        + quote(hash(bytes))
        + " ] || fail 'Staged asset hash mismatch'\n";
  }

  public static String guard() {
    return "set -eu\n"
        + "fail() { echo \"$*\" >&2; exit 1; }\n"
        + "[ \"$(id -u)\" = 0 ] || fail 'Root required'\n"
        + Firmware.modelShellTest()
        + " || fail 'Only "
        + Firmware.SUPPORTED_MODELS_TEXT
        + " is supported'\n"
        + Firmware.shellTest()
        + " || fail 'Only "
        + Firmware.SUPPORTED_TEXT
        + " is supported'\n";
  }

  public static String lock(String id) {
    if (!id.matches("[a-z-]+")) throw new IllegalArgumentException("Invalid lock name");
    return "[ ! -L /data/adb/oppopilot ] || fail 'Unsafe state directory'\n"
        + "mkdir -p /data/adb/oppopilot\n"
        + "chmod 700 /data/adb/oppopilot\n"
        + "LOCK=/data/adb/oppopilot/"
        + id
        + ".lock\n"
        + "mkdir \"$LOCK\" || fail 'An operation or recovery lock exists; inspect before"
        + " retrying'\n"
        + "trap 'rm -rf \"$LOCK\"' EXIT\n"
        + "umask 077\n";
  }

  /**
   * Like {@link #lock}, but first waits (up to {@code seconds}) while a boot helper holds the lock
   * for a swap, as the Wi-Fi helper does after a boot or soft reboot. A boot-held lock whose owner
   * process is gone is removed; the helper's own pending marker still records an unfinished swap.
   */
  public static String lockAfterBoot(String id, int seconds) {
    if (!id.matches("[a-z-]+")) throw new IllegalArgumentException("Invalid lock name");
    return "BL=/data/adb/oppopilot/"
        + id
        + ".lock\n"
        + "waited=0\n"
        + "while [ -f \"$BL/boot-owner\" ]; do\n"
        + " owner=$(cat \"$BL/boot-owner\" 2>/dev/null || true)\n"
        + " case \"$owner\" in ''|*[!0-9]*) break ;; esac\n"
        + " if ! kill -0 \"$owner\" 2>/dev/null; then rm -rf \"$BL\"; break; fi\n"
        + " [ \"$waited\" -lt "
        + seconds
        + " ] || fail 'The startup helper is still changing the driver; try again in a minute.'\n"
        + " sleep 1; waited=$((waited + 1))\n"
        + "done\n"
        + lock(id);
  }

  public static String packageName(String value) {
    if (!value.matches("[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+"))
      throw new IllegalArgumentException("Invalid package name");
    return value;
  }

  /**
   * Resets ColorOS 17's {@code boot_monitor_service} and {@code BootProtector} restart counters so
   * intentional userspace soft reboots do not trip {@code persist.sys.boot_monitor.mode=pms_restore}
   * ("special safe mode", which skips {@code /data/app} updates for {@code com.android.vending} and
   * reverts Google Play Store to its launcherless system stub) or escalate to a forced full reboot
   * ({@code opex_incremental_disable} / {@code recovery}).
   */
  private static final String RESET_BOOT_MONITOR =
      "rm -f /metadata/boot_monitor/clear_next_boot /metadata/boot_monitor/repair_exhausted 2>/dev/null || true; "
          + "setprop persist.sys.boot_monitor.mode normal 2>/dev/null || /data/adb/ksu/bin/resetprop persist.sys.boot_monitor.mode normal 2>/dev/null || true; "
          + "setprop sys.system_server.start_count 0 2>/dev/null || /data/adb/ksu/bin/resetprop sys.system_server.start_count 0 2>/dev/null || true; "
          + "setprop sys.bootprotector.bootabnormal false 2>/dev/null || /data/adb/ksu/bin/resetprop sys.bootprotector.bootabnormal false 2>/dev/null || true; "
          + "if [ -n \"$(getprop init.svc.boot_monitor_service 2>/dev/null)\" ]; then "
          + "stop boot_monitor_service 2>/dev/null || true; "
          + "sleep 0.2; "
          + "start boot_monitor_service 2>/dev/null || true; "
          + "fi; ";

  /**
   * KernelSU soft reboot: stops any lingering Vector daemon so a duplicate instance cannot crash
   * the new one on startup, resets ColorOS's {@code boot_monitor_service} / {@code BootProtector}
   * crash-loop state (and installs an {@code emulated-soft-reboot.d} hook so direct KernelSU
   * soft reboots stay safe too), then runs {@code ksud soft-reboot} detached so it outlives this
   * root shell. When {@code ksud}'s UAPI version mismatches a late-loaded KernelSU kernel module
   * (where {@code ksud soft-reboot} silently skips with exit 0), falls back to the same
   * userspace-only emulated soft-reboot sequence under KernelSU's BusyBox standalone mode. Ember
   * never runs a full reboot; on a temporary root that would lose root. {@code manual} is shown on
   * refusal.
   */
  /**
   * Resolves the KernelSU CLI binary across both permanent KernelSU ({@code /data/adb/ksud} or
   * {@code /data/adb/ksu/bin/ksud}) and late-loaded/temporary root installations. Sets {@code
   * $KSUD} or fails with {@code failMsg}.
   */
  public static String resolveKsud(String failMsg) {
    return "KSUD=''\n"
        + "for _k in /data/adb/ksud /data/adb/ksu/bin/ksud; do\n"
        + " if [ -x \"$_k\" ]; then KSUD=\"$_k\"; break; fi\n"
        + "done\n"
        + "[ -n \"$KSUD\" ] || fail "
        + quote(failMsg)
        + "\n";
  }

  /** Resolves KernelSU/APatch BusyBox into {@code $BB} (empty if unavailable). */
  public static String resolveBusybox() {
    return "BB=''\n"
        + "for _b in /data/adb/ksu/bin/busybox /data/adb/ap/bin/busybox; do\n"
        + " if [ -x \"$_b\" ]; then BB=\"$_b\"; break; fi\n"
        + "done\n";
  }

  /**
   * Unmounts Vector's bind-mounted {@code dex2oat} wrappers in init's mount namespace before a soft
   * reboot. Mounts survive userspace soft reboots; if left mounted, the restarted {@code vectord}
   * binds its wrapper on top of itself and any subsequent APK install triggers infinite self-exec
   * recursion ({@code --inline-max-code-units=0} × thousands) until Watchdog kills system_server.
   */
  private static final String UNMOUNT_VECTOR_DEX2OAT =
      "for _d in /apex/com.android.art/bin/dex2oat64 /apex/com.android.art/bin/dex2oat32; do "
          + "_n=0; while grep -q \" $_d \" /proc/1/mounts 2>/dev/null && [ \"$_n\" -lt 4 ]; do "
          + "/system/bin/nsenter -t 1 -m -- umount -l \"$_d\" 2>/dev/null || umount -l \"$_d\" 2>/dev/null || break; "
          + "_n=$((_n + 1)); done; done; ";

  public static String softReboot(String manual) {
    String bmsHookDir = "/data/adb/emulated-soft-reboot.d";
    String bmsHook = bmsHookDir + "/oppopilot-boot-monitor.sh";
    String how = manual.replace("'", "");
    return guard()
        + resolveKsud("KernelSU tools not found. " + how)
        + resolveBusybox()
        + "\"$KSUD\" help soft-reboot >/dev/null 2>&1 || fail 'This KernelSU has no soft reboot"
        + " command. " + how + "'\n"
        + "KU=$(\"$KSUD\" -V 2>/dev/null | grep -oE 'uapi:[[:space:]]*[0-9]+' | grep -oE '[0-9]+' | head -n 1 || true)\n"
        + "KI=$(\"$KSUD\" debug info 2>/dev/null | grep -oE '^uapi_version:[[:space:]]*[0-9]+' | grep -oE '[0-9]+' | head -n 1 || true)\n"
        + "EMULATE=0\n"
        + "if [ -n \"$KU\" ] && [ -n \"$KI\" ] && [ \"$KU\" != \"$KI\" ]; then\n"
        + "  [ -n \"$BB\" ] || fail 'KernelSU UAPI mismatch (ksud='$KU', kernel='$KI') and busybox not found. " + how + "'\n"
        + "  EMULATE=1\n"
        + "fi\n"
        + "if [ -d /data/adb ] && [ ! -L " + bmsHookDir + " ] && [ ! -L " + bmsHook + " ]; then\n"
        + "  mkdir -p " + bmsHookDir + " 2>/dev/null || true\n"
        + "  cat > " + bmsHook + ".tmp <<'OPPOPILOT_BMS'\n"
        + "#!/system/bin/sh\n"
        + RESET_BOOT_MONITOR + UNMOUNT_VECTOR_DEX2OAT + "\n"
        + "OPPOPILOT_BMS\n"
        + "  chmod 0755 " + bmsHook + ".tmp 2>/dev/null || true\n"
        + "  mv -f " + bmsHook + ".tmp " + bmsHook + " 2>/dev/null || rm -f " + bmsHook + ".tmp 2>/dev/null || true\n"
        + "fi\n"
        + "setsid sh -c 'sleep 1; "
        + "KSUD=\"$2\"; BB=\"$3\"; "
        + "for p in $(pidof vectord 2>/dev/null); do kill -9 \"$p\" 2>/dev/null || true; done; "
        + "rm -f /data/adb/lspd/.cli_sock 2>/dev/null || true; "
        + UNMOUNT_VECTOR_DEX2OAT
        + "if [ \"$1\" != 1 ]; then "
        + RESET_BOOT_MONITOR
        + "exec \"$KSUD\" soft-reboot; fi; "
        + "export ASH_STANDALONE=1; "
        + "export PATH=/data/adb/ksu/bin:/system/bin:/vendor/bin:$PATH; "
        + "/data/adb/ksu/bin/resetprop sys.boot_completed 0 2>/dev/null || setprop sys.boot_completed 0; "
        + "for d in /data/adb/modules/*; do "
        + "[ -d \"$d\" ] && [ ! -f \"$d/disable\" ] && [ ! -f \"$d/remove\" ] || continue; "
        + "[ -f \"$d/emulated-soft-reboot.sh\" ] && \"$BB\" sh \"$d/emulated-soft-reboot.sh\" || true; "
        + "done; "
        + "stop; "
        + "i=0; while [ $i -lt 30 ]; do pidof zygote64 >/dev/null 2>&1 || break; sleep 0.2; i=$((i + 1)); done; "
        + RESET_BOOT_MONITOR
        + "for d in /data/adb/modules/*; do "
        + "[ -d \"$d\" ] && [ ! -f \"$d/disable\" ] && [ ! -f \"$d/remove\" ] || continue; "
        + "[ -f \"$d/post-fs-data.sh\" ] && \"$BB\" sh \"$d/post-fs-data.sh\" || true; "
        + "done; "
        + "start; sleep 0.2; "
        + "for d in /data/adb/modules/*; do "
        + "[ -d \"$d\" ] && [ ! -f \"$d/disable\" ] && [ ! -f \"$d/remove\" ] || continue; "
        + "[ -f \"$d/service.sh\" ] && \"$BB\" sh \"$d/service.sh\" </dev/null >/dev/null 2>&1 & "
        + "done; "
        + "for s in /data/adb/service.d/*.sh; do "
        + "[ -f \"$s\" ] && \"$BB\" sh \"$s\" </dev/null >/dev/null 2>&1 & "
        + "done' _ \"$EMULATE\" \"$KSUD\" \"$BB\" </dev/null >/dev/null 2>&1 &\n"
        + "echo started\n";
  }

  /**
   * Full kernel reboot, strictly for permanent KernelSU root when explicitly confirmed by the
   * user. Resets ColorOS's {@code boot_monitor} first and runs detached so the root shell exits
   * cleanly. Never offered on temporary or unknown root modes.
   */
  public static String fullReboot() {
    return guard()
        + "setsid sh -c 'sleep 1; "
        + RESET_BOOT_MONITOR
        + "/system/bin/svc power reboot 2>/dev/null || /system/bin/reboot' </dev/null >/dev/null 2>&1 &\n"
        + "echo started\n";
  }
}
