// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.wifi;

import android.content.Context;
import dev.mokomis.oppopilot.core.*;
import java.util.*;

final class WifiDashboard {
  static List<DashboardControl> read(Context c, FeatureHost h) throws Exception {
    AndroidAssets assets = new AndroidAssets(c);
    WifiStatus s = WifiStatus.read(h.root(), assets);
    CapabilityRepository capability = new CapabilityRepository(h.root());
    DriverRepository driver = new DriverRepository(assets, h.root());
    boolean native6g = s.bands.equals("native");
    Boolean bands = (s.bands.equals("7") || native6g) ? true : s.bands.equals("3") ? false : null;
    Boolean applied =
        s.pending
            ? null
            : s.load.equals("patched")
                ? true
                : s.load.equals("stock") || !s.installed ? false : null;
    return Arrays.asList(
        new DashboardControl(
            "Wi-Fi 7 / 6 GHz access",
            native6g
                ? "Native · 6 GHz unrestricted by ROM"
                : "Saved setting · applies after a reboot",
            "Wi-Fi: " + s.connection,
            bands,
            "wifi",
            "Allows the 6 GHz band after the next reboot. Your router decides which standard and"
                + " width you actually get.",
            "The tablet goes back to 2.4 and 5 GHz after the next reboot. 6 GHz networks will no"
                + " longer be available.",
            native6g ? null : capability::set)
            .fixes(WifiFeature.ACCESS),
        new DashboardControl(
            "Custom Wi-Fi driver",
            "Running this boot: "
                + (s.load.equals("patched")
                    ? "custom"
                    : s.load.equals("stock") ? "stock" : "not verified")
                + " · Load at startup: "
                + (s.startup ? "on" : "off"),
            s.installed ? "Installed" : "Not installed",
            applied,
            "wifi",
            "Ember installs the patched copy of this tablet's driver if needed and restarts"
                + " Wi-Fi with it. Wi-Fi disconnects for a few seconds; keep USB connected in case"
                + " you need to recover.",
            "The stock driver is restored and no longer replaced at startup. Wi-Fi disconnects for"
                + " a few seconds. Wi-Fi 7 / 6 GHz access stays as it is.",
            enabled -> {
              if (enabled) {
                if (!s.installed) driver.install();
                return driver.apply();
              }
              return driver.uninstall();
            })
            .fixes(WifiFeature.DRIVER),
        new DashboardControl(
            "Wi-Fi thermal workaround",
            "Saved choice · the firmware can't confirm its thresholds",
            s.installed ? "" : "Needs the custom driver installed",
            s.installed ? s.thermal : null,
            "wifi",
            "The firmware throttle points go from 90 / 105 °C to 118 / 125 °C and are re-sent after"
                + " every connection. This weakens the chip's own heat protection.",
            "The firmware goes back to 90 / 105 °C and Ember stops re-sending the workaround."
                + " The short transmit pauses may return.",
            driver::thermal)
            .fixes(WifiFeature.THERMAL));
  }
}
