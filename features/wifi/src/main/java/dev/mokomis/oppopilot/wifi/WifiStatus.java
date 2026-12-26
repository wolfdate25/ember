// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.wifi;

import dev.mokomis.oppopilot.core.*;
import java.io.StringReader;
import java.util.Properties;

/** Read-only snapshot: saved choices, manager load records, and association stay distinct. */
final class WifiStatus {
  final String bands, connection, load;
  final boolean installed, startup, thermal, current, pending;

  private WifiStatus(Properties p) {
    bands = p.getProperty("bands", "unknown");
    connection = p.getProperty("connection", "Unknown");
    load = p.getProperty("load", "unknown");
    installed = "yes".equals(p.getProperty("installed"));
    startup = "yes".equals(p.getProperty("startup"));
    thermal = "yes".equals(p.getProperty("thermal"));
    current = "yes".equals(p.getProperty("current"));
    pending = "yes".equals(p.getProperty("pending"));
  }

  static WifiStatus read(RootExecutor root, AssetSource assets) throws Exception {
    String bootHash = Shell.hash(assets.read("oppopilot/wifi/boot.sh"));
    String runtimeHash = Shell.hash(assets.read("oppopilot/wifi/runtime.sh"));
    String raw =
        root.run(
            Shell.guard()
                + assets.text("oppopilot/wifi/runtime.sh")
                + "\n"
                + "bands=$(sed -n 's/^[[:space:]]*BandCapability=//p'"
                + " /mnt/vendor/persist/wlan/WCNSS_qcom_cfg.ini 2>/dev/null || true)\n"
                + "case \"$bands\" in 3|7) echo bands=$bands;; '') if [ -f"
                + " /mnt/vendor/persist/wlan/WCNSS_qcom_cfg.ini ]; then echo bands=native; else echo"
                + " bands=unknown; fi;; *) echo bands=unknown;; esac\n"
                + "installed=no; owned=no\n"
                + "if [ -f \"$W/ready\" ] && [ -f \"$W/patched.ko\" ] && [ \"$(sha"
                + " \"$W/patched.ko\")\" = \"$PATCHED_SHA\" ]; then installed=yes; fi\n"
                + "echo installed=$installed\n"
                + "B=/data/adb/service.d/oppopilot-wifi.sh\n"
                + "if [ -f \"$B\" ] && [ -f \"$W/boot.sha\" ] && [ \"$(sha \"$B\")\" = \"$(cat"
                + " \"$W/boot.sha\")\" ]; then owned=yes; fi\n"
                + "if [ \"$installed\" = yes ] && [ \"$owned\" = yes ] && [ -f"
                + " \"$W/driver-enabled\" ] && [ ! -f \"$W/disabled\" ]; then echo startup=yes;"
                + " fi\n"
                + "if [ -f \"$W/thermal-enabled\" ]; then echo thermal=yes; fi\n"
                + "if [ -f \"$W/pending\" ]; then echo pending=yes; fi\n"
                + "if [ \"$owned\" = yes ] && [ \"$(sha \"$B\")\" = "
                + Shell.quote(bootHash)
                + " ] && [ -f \"$W/runtime.sh\" ] && [ \"$(sha \"$W/runtime.sh\")\" = "
                + Shell.quote(runtimeHash)
                + " ]; then echo current=yes; fi\n"
                + "if [ -d /sys/module/qca_cld3_wcn7750 ] && [ -f \"$W/loaded-boot\" ] && cmp -s"
                + " \"$W/loaded-boot\" /proc/sys/kernel/random/boot_id; then\n"
                + " case \"$(cat \"$W/loaded\")\" in patched) echo load=patched;; stock) echo"
                + " load=stock;; esac\n"
                + "fi\n"
                + "link=$(cmd wifi status </dev/null 2>&1 || true)\n"
                + "case \"$link\" in *'is not connected'*) echo connection=Disconnected;; *'is"
                + " connected to'*) echo connection=Connected;; *) echo connection=Unknown;;"
                + " esac\n");
    Properties p = new Properties();
    p.load(new StringReader(raw));
    return new WifiStatus(p);
  }
}
