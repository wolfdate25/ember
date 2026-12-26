// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.wifi;

import dev.mokomis.oppopilot.core.*;

/** Owns driver lifecycle, not the independent persistent band-capability setting. */
public final class DriverRepository {
  private static final String W = "/data/adb/oppopilot/wifi",
      BOOT = "/data/adb/service.d/oppopilot-wifi.sh",
      LEGACY = "/data/adb/service.d/wifi-fix.sh";
  private final AssetSource assets;
  private final RootExecutor root;

  public DriverRepository(AssetSource assets, RootExecutor root) {
    this.assets = assets;
    this.root = root;
  }

  private String runtime() throws Exception {
    return assets.text("oppopilot/wifi/runtime.sh");
  }

  private String prefix() throws Exception {
    return Shell.guard() + Shell.lockAfterBoot("wifi", 60) + runtime() + "\n";
  }

  public String inspect() throws Exception {
    return root.run(
        Shell.guard()
            + runtime()
            + "\n"
            + "echo \"Stock driver SHA: $(sha \"$STOCK\")\"\n"
            + "if [ -f \"$W/ready\" ]; then\n"
            + " echo 'Ember driver backend: installed'\n"
            + " [ ! -f \"$W/disabled\" ] || echo 'Backend disabled'\n"
            + " [ ! -f \"$W/driver-enabled\" ] || echo 'Custom driver configured for boot'\n"
            + " [ ! -f \"$W/thermal-enabled\" ] || echo 'Thermal workaround configured'\n"
            + " if [ -f \"$W/loaded-boot\" ] && cmp -s \"$W/loaded-boot\""
            + " /proc/sys/kernel/random/boot_id; then echo \"Last verified load this boot: $(cat"
            + " \"$W/loaded\")\"; else echo 'Running driver not independently fingerprinted; staged"
            + " state may need apply/reboot'; fi\n"
            + " [ ! -f \"$W/pending\" ] || echo 'INCOMPLETE OPERATION: pending marker retained'\n"
            + "else echo 'Ember driver backend: not installed'; fi\n"
            + "[ ! -f "
            + LEGACY
            + " ] || echo 'Existing legacy Wi-Fi boot helper present; adoption requires"
            + " confirmation'\n"
            + "[ ! -f /data/adb/wifi-fix/disable ] || echo 'Legacy helper is disabled'\n"
            + "[ ! -f /data/adb/wifi-fix/qca_cld3_wcn7750.nomlo.ko ] || echo \"Legacy patched SHA:"
            + " $(sha /data/adb/wifi-fix/qca_cld3_wcn7750.nomlo.ko)\"\n");
  }

  private static final String STOCK_PATH = "/vendor_dlkm/lib/modules/qca_cld3_wcn7750.ko";
  private static final int DRIVER_MAX = 48 * 1024 * 1024;

  /** Reads the stock driver once via root (base64) so it can be analysed in-process. */
  byte[] readStockDriver() throws Exception {
    String b64 =
        root.run(
            Shell.guard()
                + "[ -r "
                + STOCK_PATH
                + " ] || fail 'Cannot read the stock Wi-Fi driver.'\n"
                + "base64 "
                + STOCK_PATH
                + " | tr -d '\\n'\n",
            60,
            DRIVER_MAX);
    return java.util.Base64.getMimeDecoder().decode(b64);
  }

  /**
   * Works out the no-multi-link patch from the tablet's own driver and installs the backend. Reads
   * the stock driver, finds the two guard branches in-process ({@link WifiDriverPatch}), and refuses
   * — changing nothing — if the driver's shape isn't exactly what the patch expects. The patch is
   * then applied on the tablet from Ember's offsets, each original word checked first, and the
   * resulting file's checksum must match what Ember computed before anything is staged.
   */
  public String install() throws Exception {
    WifiDriverPatch.Result r = WifiDriverPatch.analyze(readStockDriver());
    if (!r.patchable)
      throw new Exception(
          "Ember couldn't work out the no-multi-link patch for this build's Wi-Fi driver, so it"
              + " left the driver alone: "
              + String.join("; ", r.notes)
              + ". The other Wi-Fi fixes don't need the custom driver.");
    byte[] boot = assets.read("oppopilot/wifi/boot.sh");
    StringBuilder patch =
        new StringBuilder()
            .append("cp \"$STOCK\" \"$W/patched.ko\"\n")
            .append(
                "pat() { [ \"$(od -A n -t x1 -j $1 -N 4 \"$W/patched.ko\" | tr -d ' \\n')\" = \"$2\" ]"
                    + " || fail \"Unexpected bytes in the Wi-Fi driver at offset $1.\"; printf"
                    + " '\\003\\000\\000\\024' | dd of=\"$W/patched.ko\" bs=1 seek=$1 conv=notrunc"
                    + " 2>/dev/null || fail 'Driver patch write failed.'; }\n");
    for (int i = 0; i < r.offsets.length; i++)
      patch.append("pat ").append(r.offsets[i]).append(' ').append(r.originalHex[i]).append('\n');
    patch
        .append("sha \"$STOCK\" > \"$W/stock.sha\"\nsha \"$W/patched.ko\" > \"$W/patched.sha\"\n")
        .append("[ \"$(cat \"$W/stock.sha\")\" = ")
        .append(Shell.quote(r.stockSha))
        .append(" ] || fail 'The stock Wi-Fi driver changed during install.'\n")
        .append("[ \"$(cat \"$W/patched.sha\")\" = ")
        .append(Shell.quote(r.patchedSha))
        .append(" ] || fail 'The patched driver did not match what Ember computed.'\n")
        // verify_driver (in install-commit) uses these; refresh them from what we just recorded.
        .append("STOCK_SHA=$(cat \"$W/stock.sha\"); PATCHED_SHA=$(cat \"$W/patched.sha\")\n");
    return root.run(
        prefix()
            + "NEW_BOOT_SHA="
            + Shell.quote(Shell.hash(boot))
            + "\n"
            + assets.text("oppopilot/wifi/install-preflight.sh")
            + "\n"
            + Shell.stage(W + "/runtime.sh", assets.read("oppopilot/wifi/runtime.sh"))
            + Shell.stage(W + "/boot.staged", boot)
            + patch
            + assets.text("oppopilot/wifi/install-commit.sh"),
        120);
  }

  private String owned() {
    return "[ -f \"$W/ready\" ] || fail 'Install/adopt the backend first'\n"
        + BootHook.requireOwnedSha(
            BOOT, W + "/boot.sha", "Boot helper changed externally; refusing overwrite");
  }

  /** Stage an app-version update without resetting choices, baselines, or the running driver. */
  public String updateBackend() throws Exception {
    return root.run(
        prefix()
            + owned()
            + "cp -p \"$W/runtime.sh\" \"$LOCK/runtime.previous\"\ncp -p "
            + BOOT
            + " \"$LOCK/boot.previous\"\n"
            + "cp \"$W/boot.sha\" \"$LOCK/sha.previous\"\n"
            + "ok=0\n"
            + "rollback_update() { if [ \"$ok\" = 0 ]; then cp -p \"$LOCK/runtime.previous\""
            + " \"$W/runtime.sh\" && cp -p \"$LOCK/boot.previous\" "
            + BOOT
            + " && cp \"$LOCK/sha.previous\" \"$W/boot.sha\" || return 1; fi; rm -rf \"$LOCK\"; }\n"
            + "trap rollback_update EXIT\n"
            + Shell.stage(W + "/runtime.next", assets.read("oppopilot/wifi/runtime.sh"))
            + Shell.stage(W + "/boot.next", assets.read("oppopilot/wifi/boot.sh"))
            + "chmod 700 \"$W/runtime.next\" \"$W/boot.next\"\n"
            + "mv \"$W/runtime.next\" \"$W/runtime.sh\"\n"
            + "mv \"$W/boot.next\" "
            + BOOT
            + "\nsha "
            + BOOT
            + " > \"$W/boot.sha\"\n"
            + "ok=1\n"
            + "echo 'Backend updated. Choices and backups preserved; running driver unchanged.'\n");
  }

  public String apply() throws Exception {
    return root.run(
        prefix()
            + owned()
            + "verify_driver\n"
            + "no_ini_overrides\n"
            + "stop_watchers\n"
            + "rm -f \"$W/disabled\"\n"
            + "touch \"$W/driver-enabled\"\n"
            + "swap_driver patched\n"
            + "nohup sh "
            + BOOT
            + " watch > \"$W/watcher-log\" 2>&1 < /dev/null &\n"
            + "echo 'Patched driver loaded; wlan0 verified. Network association is separate."
            + " Thermal choice is preserved.'\n",
        110);
  }

  public String thermal(boolean on) throws Exception {
    return root.run(
        prefix()
            + owned()
            + "[ ! -f \"$W/disabled\" ] || fail 'Backend is disabled'\n"
            + "[ -f \"$W/loaded-boot\" ] && cmp -s \"$W/loaded-boot\""
            + " /proc/sys/kernel/random/boot_id || fail 'Apply the staged backend before changing"
            + " live thermal settings'\n"
            + (on
                ? "touch \"$W/thermal-enabled\"\nthermal on || fail 'Thermal command rejected'\n"
                : "rm -f \"$W/thermal-enabled\"\n"
                    + "thermal off || fail 'Stock thermal command rejected; reload Wi-Fi firmware"
                    + " before claiming restoration'\n")
            + "echo 'Thermal command submitted. Firmware offers no verified threshold readback;"
            + " this is not measured confirmation.'\n");
  }

  /**
   * Finishes a driver operation that was interrupted (its pending marker is still there). No swap
   * can be running: this holds the Wi-Fi lock, which the startup helper takes while swapping. When
   * this kernel boot's verified load record matches the interrupted target and that module and
   * wlan0 are present, the load had completed: the marker is cleared. Otherwise the stock driver is
   * reloaded and checked. Wi-Fi is then turned on. The watcher restarts unless disabled.
   */
  public String finishInterrupted() throws Exception {
    return root.run(
        prefix()
            + owned()
            + "[ -f \"$W/pending\" ] || fail 'No interrupted driver operation to finish.'\n"
            + "no_ini_overrides\n"
            + "stop_watchers\n"
            + "want=$(cat \"$W/pending\")\n"
            + "case \"$want\" in patched|stock) ;; *) want=unknown ;; esac\n"
            + "if [ \"$want\" != unknown ] && same_boot_load \"$want\"; then\n"
            + " rm -f \"$W/pending\"\n"
            + " log \"Interrupted $want load had completed (verified this boot); marker cleared\"\n"
            + " result=\"The $want driver had finished loading in this boot; nothing was reloaded.\"\n"
            + "else\n"
            + " wifi_toggle disable || true\n"
            + " sleep 3\n"
            + " if [ -d /sys/module/qca_cld3_wcn7750 ]; then rmmod qca_cld3_wcn7750 || fail 'Could"
            + " not unload the running driver; the marker was kept. Keep USB connected.'; fi\n"
            + " insmod \"$STOCK\" prealloc_disabled=1 || fail 'The stock driver did not load; the"
            + " marker was kept. Keep USB connected.'\n"
            + " wait_interface || fail 'The stock driver loaded but wlan0 did not appear; the marker"
            + " was kept.'\n"
            + " printf stock > \"$W/loaded\"\n"
            + " cat /proc/sys/kernel/random/boot_id > \"$W/loaded-boot\"\n"
            + " rm -f \"$W/pending\"\n"
            + " log 'Interrupted operation: state unverified, stock driver reloaded; marker cleared'\n"
            + " result='The state could not be confirmed, so the stock driver was reloaded and wlan0"
            + " checked.'\n"
            + " sleep 3\n"
            + "fi\n"
            + "wifi_toggle enable || result=\"$result Turn Wi-Fi on in Settings.\"\n"
            + "if [ ! -f \"$W/disabled\" ]; then nohup sh "
            + BOOT
            + " watch > \"$W/watcher-log\" 2>&1 < /dev/null & fi\n"
            + "echo \"$result\"\n",
        110);
  }

  public String disable() throws Exception {
    return root.run(
        prefix()
            + owned()
            + "touch \"$W/disabled\"\n"
            + "stop_watchers\n"
            + "echo 'Boot/runtime reapplication disabled. The currently loaded driver and last"
            + " thermal values remain until stock restore or reboot.'\n");
  }

  public String uninstall() throws Exception {
    return root.run(
        prefix()
            + owned()
            + "no_ini_overrides\n"
            + "touch \"$W/disabled\"\n"
            + "stop_watchers\n"
            + "# Driver reload clears firmware-only thermal values; do not leave a reapply loop.\n"
            + "swap_driver stock\n"
            + "rm "
            + BOOT
            + "\n"
            + "rm -f \"$W/ready\" \"$W/driver-enabled\" \"$W/thermal-enabled\"\n"
            + "rm -f \"$W/patched.ko\"\n"
            + "echo 'Custom backend uninstalled. Stock driver loaded and wlan0 verified. Original"
            + " legacy loader backup is retained outside service.d and will not auto-reinstall the"
            + " patch.'\n",
        110);
  }
}
