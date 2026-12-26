// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.controller;

import dev.mokomis.oppopilot.core.*;

public final class ControllerRepository {
  private static final String C = "/data/adb/oppopilot/controller",
      BOOT = "/data/adb/service.d/oppopilot-controller.sh",
      LEGACY = "/data/adb/service.d/rumblebridged.sh";
  private final AssetSource assets;
  private final RootExecutor root;

  public ControllerRepository(AssetSource assets, RootExecutor root) {
    this.assets = assets;
    this.root = root;
  }

  private String prefix() {
    return Shell.guard() + Shell.lock("controller") + "C=" + C + "\n";
  }

  private String stop() {
    return "for script in "
        + LEGACY
        + " "
        + BOOT
        + "; do\n"
        + " for p in $(pgrep -f \"^([^ ]*/busybox |busybox )?(/system/bin/)?sh $script$\" || true);"
        + " do kill \"$p\" 2>/dev/null || true; done\n"
        + "done\n"
        + "# The daemon name is owned by this feature; save the old binary/config before"
        + " adopting.\n"
        + "pkill -x rumblebridged 2>/dev/null || true\n"
        + "sleep 1\n"
        + "[ ! -d \"$C/running\" ] || rm -rf \"$C/running\"\n";
  }

  private String ownership() {
    return "[ -f \"$C/ready\" ] || fail 'Install/adopt the managed daemon first'\n"
        + BootHook.requireOwnedSha(BOOT, C + "/boot.sha", "Controller boot helper changed externally");
  }

  public String inspect() throws Exception {
    return root.run(
        Shell.guard()
            + "if [ -f "
            + C
            + "/ready ]; then echo 'Managed daemon installed'; else echo 'Managed daemon not"
            + " installed; existing Rumblebridge may still serve controls'; fi\n"
            + "[ ! -f "
            + LEGACY
            + " ] || echo 'Legacy Rumblebridge boot helper present'\n"
            + "pidof rumblebridged || true\n"
            + "[ ! -f "
            + C
            + "/disabled ] || echo 'Managed daemon disabled'\n");
  }

  public String install() throws Exception {
    byte[] boot = assets.read("oppopilot/controller/boot.sh");
    return root.run(
        prefix()
            + "NEW_BOOT_SHA="
            + Shell.quote(Shell.hash(boot))
            + "\n"
            + assets.text("oppopilot/controller/install.sh")
            + "\n"
            + Shell.stage(C + "/rumblebridged", assets.read("oppopilot/controller/rumblebridged"))
            + Shell.stage(C + "/boot.staged", boot)
            + assets.text("oppopilot/controller/install-commit.sh"));
  }

  public String update() throws Exception {
    return root.run(
        prefix()
            + ownership()
            + "cp -p \"$C/rumblebridged\" \"$LOCK/daemon.previous\"\ncp -p "
            + BOOT
            + " \"$LOCK/boot.previous\"\n"
            + "cp \"$C/daemon.sha\" \"$LOCK/daemon.sha\"\n"
            + "cp \"$C/boot.sha\" \"$LOCK/boot.sha\"\n"
            + "ok=0\n"
            + "rollback_update() { if [ \"$ok\" = 0 ]; then cp -p \"$LOCK/daemon.previous\""
            + " \"$C/rumblebridged.restore\" && mv \"$C/rumblebridged.restore\""
            + " \"$C/rumblebridged\" && cp -p \"$LOCK/boot.previous\" "
            + BOOT
            + " && cp \"$LOCK/daemon.sha\" \"$C/daemon.sha\" && cp \"$LOCK/boot.sha\""
            + " \"$C/boot.sha\" || return 1; fi; rm -rf \"$LOCK\"; }\n"
            + "trap rollback_update EXIT\n"
            + Shell.stage(C + "/daemon.next", assets.read("oppopilot/controller/rumblebridged"))
            + Shell.stage(C + "/boot.next", assets.read("oppopilot/controller/boot.sh"))
            + "chmod 700 \"$C/daemon.next\" \"$C/boot.next\"\n"
            + "mv \"$C/daemon.next\" \"$C/rumblebridged\"\n"
            + "mv \"$C/boot.next\" "
            + BOOT
            + "\nsha256sum \"$C/rumblebridged\" | cut -d' ' -f1 > \"$C/daemon.sha\"\nsha256sum "
            + BOOT
            + " | cut -d' ' -f1 > \"$C/boot.sha\"\n"
            + "ok=1\n"
            + "echo 'Controller update staged. Config and tokens retained. Start/restart to"
            + " activate the staged native daemon.'\n");
  }

  public String start() throws Exception {
    return root.run(
        prefix()
            + ownership()
            + "[ \"$(sha256sum \"$C/rumblebridged\" | cut -d' ' -f1)\" = \"$(cat"
            + " \"$C/daemon.sha\")\" ] || fail 'Daemon binary changed externally'\n"
            + stop()
            + "rm -f \"$C/disabled\"\nnohup sh "
            + BOOT
            + " > \"$C/supervisor-log\" 2>&1 < /dev/null &\n"
            + "sleep 1\n"
            + "pidof rumblebridged >/dev/null || fail 'Daemon did not start; inspect recovery"
            + " log'\n"
            + "echo 'Rumblebridge daemon started. Reopen games to see the virtual controller if"
            + " needed.'\n");
  }

  public String stopService() throws Exception {
    return root.run(
        prefix()
            + ownership()
            + "touch \"$C/disabled\"\n"
            + stop()
            + "echo 'Controller service stopped and disabled at boot. The physical controller is"
            + " released.'\n");
  }

  public String uninstall() throws Exception {
    return root.run(
        prefix()
            + ownership()
            + "touch \"$C/disabled\"\n"
            + stop()
            + "rm "
            + BOOT
            + "\n"
            + "rm -f \"$C/ready\" \"$C/rumblebridged\"\n"
            + "echo 'Managed service removed. Configuration and original loader backup retained;"
            + " old root helper is not re-enabled automatically.'\n");
  }
}
