// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.gpu;

import dev.mokomis.oppopilot.core.*;

public final class GpuRepository {
  private static final String DIR = "/sys/class/kgsl/kgsl-3d0";
  private final RootExecutor root;
  private AssetSource assets;

  public GpuRepository(RootExecutor root) {
    this.root = root;
  }

  public GpuRepository(RootExecutor root, AssetSource assets) {
    this.root = root;
    this.assets = assets;
  }

  public String configureStartup(boolean enabled) throws Exception {
    if (assets == null) throw new IllegalStateException("No GPU boot assets configured");
    String boot = "/data/adb/service.d/oppopilot-gpu.sh";
    String sha = "/data/adb/oppopilot/gpu/boot.sha";
    String prefix =
        Shell.guard()
            + Shell.lock("gpu")
            + nodes()
            + "D=/data/adb/oppopilot/gpu\nmkdir -p \"$D\"\nchmod 700 \"$D\"\n"
            + BootHook.verifyOptionalSha(boot, sha, "GPU boot helper changed externally");
    if (!enabled)
      return root.run(
          prefix
              + "rm -f "
              + boot
              + " \"$D/startup-mhz\" \"$D/boot-pending\"\n"
              + "echo 'Startup GPU application disabled; live settings unchanged.'\n");
    return root.run(
        prefix
            + "if [ -f /data/user/0/dev.mokomis.adrenofloor/shared_prefs/floor.xml ] && grep -q"
            + " 'name=\"boot\" value=\"true\"'"
            + " /data/user/0/dev.mokomis.adrenofloor/shared_prefs/floor.xml; then fail 'Turn off"
            + " Apply at startup in the old GPU app first'; fi\n"
            + "mhz=$(cat \"$F\")\n"
            + "case \"$mhz\" in 1025|1150|1225) ;; *) fail 'Select a supported manual floor before"
            + " enabling startup';; esac\n"
            + assetsBoot()
            + BootHook.installFromStaged("/data/adb/oppopilot/gpu/boot.next", boot, sha, "700")
            + "printf '%s' \"$mhz\" > \"$D/startup.next\"\n"
            + "mv \"$D/startup.next\" \"$D/startup-mhz\"\n"
            + "rm -f \"$D/boot-pending\"\n"
            + "echo 'Current floor staged for startup. No reboot was performed.'\n");
  }

  private String assetsBoot() throws Exception {
    return Shell.stage("/data/adb/oppopilot/gpu/boot.next", assets.read("oppopilot/gpu/boot.sh"));
  }

  private String nodes() {
    return "G="
        + DIR
        + "\n"
        + "F=$G/gmu/dcvs_tunables/min_freq_mhz\n"
        + "I=$G/ifpc\n"
        + "[ -f \"$F\" ] && [ -f \"$I\" ] && [ -f \"$G/freq_table_mhz\" ] || fail 'Unsupported GPU"
        + " nodes'\n";
  }

  public String inspect() throws Exception {
    return root.run(
        Shell.guard()
            + nodes()
            + "echo \"Floor MHz: $(cat \"$F\")\"\n"
            + "echo \"IFPC: $(cat \"$I\")\"\n"
            + "echo \"Supported MHz: $(cat \"$G/freq_table_mhz\")\"\n"
            + "echo \"GPU temperature (driver units): $(cat \"$G/temp\" 2>/dev/null || echo"
            + " unavailable)\"\n");
  }

  /** Whether Ember's boot helper will reapply a floor; read-only. */
  public boolean startupEnabled() throws Exception {
    return root.run(
            Shell.guard()
                + "if [ -f /data/adb/service.d/oppopilot-gpu.sh ] && [ -f"
                + " /data/adb/oppopilot/gpu/startup-mhz ]; then echo yes; else echo no; fi\n")
        .trim()
        .equals("yes");
  }

  public String set(int mhz) throws Exception {
    if (mhz != -1 && mhz != 1025 && mhz != 1150 && mhz != 1225)
      throw new IllegalArgumentException("Unsupported floor");
    String ifpc = mhz == -1 ? "1" : "0";
    String clearStartup =
        mhz == -1
            ? BootHook.verifyOptionalSha(
                "/data/adb/service.d/oppopilot-gpu.sh",
                "/data/adb/oppopilot/gpu/boot.sha",
                "GPU boot helper changed externally")
            : "";
    return root.run(
        Shell.guard()
            + Shell.lock("gpu")
            + nodes()
            + clearStartup
            + "if dumpsys activity services dev.mokomis.adrenofloor | grep -q 'WatchService'; then"
            + " fail 'Disable the old GPU Only while streaming watcher before changing ownership';"
            + " fi\n"
            + (mhz == -1
                ? ""
                : "case \" $(cat \"$G/freq_table_mhz\") \" in *' "
                    + mhz
                    + " '*) ;; *) fail 'This frequency is not in the GPU table';; esac\n")
            + "old_f=$(cat \"$F\"); old_i=$(cat \"$I\")\n"
            + "[ -f /data/adb/oppopilot/gpu-original ] || printf '%s %s\\n"
            + "' \"$old_f\" \"$old_i\" > /data/adb/oppopilot/gpu-original\n"
            + "ok=0\n"
            + "rollback() { if [ \"$ok\" = 0 ]; then echo \"$old_f\" > \"$F\"; echo \"$old_i\" >"
            + " \"$I\"; fi; rm -rf \"$LOCK\"; }\n"
            + "trap rollback EXIT\n"
            + "echo "
            + mhz
            + " > \"$F\"\necho "
            + ifpc
            + " > \"$I\"\n[ \"$(cat \"$F\")\" = "
            + mhz
            + " ] && [ \"$(cat \"$I\")\" = "
            + ifpc
            + " ] || fail 'GPU readback mismatch; restoring previous values'\n"
            + (mhz == -1
                ? "rm -f /data/adb/service.d/oppopilot-gpu.sh /data/adb/oppopilot/gpu/startup-mhz"
                    + " /data/adb/oppopilot/gpu/boot-pending\n"
                : "")
            + "ok=1\n"
            + "echo 'GPU settings applied and verified. They reset at reboot.'\n");
  }
}
