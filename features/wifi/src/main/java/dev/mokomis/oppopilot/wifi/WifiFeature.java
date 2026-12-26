// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.wifi;

import android.content.Context;
import android.view.View;
import android.widget.*;
import dev.mokomis.oppopilot.core.*;
import java.util.*;
import java.util.concurrent.Callable;

public final class WifiFeature implements Feature {
  static final Fix ACCESS =
      new Fix(
          "wifi.access",
          "Wi-Fi 7 / 6 GHz access",
          "The tablet's Wi-Fi configuration hides 6 GHz networks, and Wi-Fi 7's widest channels"
              + " live there.",
          "The radio's configuration file sets BandCapability=3, which allows only 2.4 GHz and 5"
              + " GHz. Networks on the 6 GHz band never show up, so the tablet can't use Wi-Fi 7's"
              + " 320 MHz channels even though the hardware supports them.",
          "Changes that single value to 7 (2.4 + 5 + 6 GHz) in the radio's persistent"
              + " configuration. Every other line in the file is preserved, and the original file"
              + " is kept so you can restore it. The radio reads the setting at startup, so it"
              + " takes effect after a reboot.",
          "This only makes the band available. Your router decides which standard and channel"
              + " width you actually get. The country/regulatory setting is not changed.");

  static final Fix DRIVER =
      new Fix(
          "wifi.driver",
          "Custom Wi-Fi driver (no multi-link)",
          "With light traffic the link drops from 320 MHz to 80 MHz, causing flicker and dropped"
              + " frames when streaming.",
          "On a Wi-Fi 7 network the tablet connects as a multi-link device. In that mode the"
              + " firmware re-picks the channel width every 100 ms based on how busy the tablet"
              + " is: light traffic gets 80 MHz, heavy traffic 320 MHz. A game stream showing a"
              + " loading screen or a frame-capped game sends little, the link narrows, and the"
              + " next burst arrives on a link too narrow to carry it. No Android or driver"
              + " setting turns this off.",
          "Ember reads this tablet's own stock Wi-Fi driver, works out where the two multi-link"
              + " guard instructions are for this exact firmware, and copies the driver with just"
              + " those two changed, so it connects as Wi-Fi 7 without multi-link and the width"
              + " switching never starts. It finds the spots by name in the driver rather than"
              + " relying on a fixed checksum, so it adapts to ColorOS 17 updates; if the driver's"
              + " shape has changed and the spots aren't clear, it refuses and leaves the driver"
              + " alone. The original file on the system partition is never modified, and a startup"
              + " helper loads the copy after every boot.",
          "Loading or removing the driver disconnects Wi-Fi for a few seconds, so keep USB"
              + " debugging available. This is not a width lock: 320 MHz still depends on your"
              + " router. Ember checks each changed instruction and the result before loading it,"
              + " but the patch is only verified on the one firmware it was built on; on a new"
              + " build it's best-effort, so keep USB available the first time.");

  static final Fix THERMAL =
      new Fix(
          "wifi.thermal",
          "Wi-Fi thermal workaround",
          "A faulty temperature sensor makes Wi-Fi pause for a moment about ten times a minute,"
              + " at any temperature, even when the tablet is idle.",
          "One of the Wi-Fi chip's seven temperature sensors (sensor 6) now and then returns a"
              + " single false sample of 60 to 112 °C while the other six read a steady 38 to 40"
              + " °C. A separate board sensor next to the chip stayed at 34 to 35 °C through every"
              + " false reading, so the heat isn't real. The firmware starts throttling at 90 °C,"
              + " so each false reading above that pauses all transmission for 15 to 100 ms. In a"
              + " stream that shows up as audio dropouts and bursts of lost video. The fault"
              + " doesn't need heat: it happens on a cool, idle tablet. Heat only matters because"
              + " the false readings add on top of the chip's real temperature, so a hotter chip"
              + " gives higher spikes.",
          "Sends one firmware command that raises the throttle thresholds from 90 / 105 °C to"
              + " 118 / 125 °C, above the false readings. The sensor still glitches; the firmware"
              + " just stops acting on it. The firmware forgets the setting whenever Wi-Fi"
              + " restarts, so Ember's Wi-Fi helper sends it again after each connection. Measured"
              + " with a one-minute ping test and the chip at 38 to 40 °C: stock thresholds gave"
              + " 3 to 6 of the longer stalls of about 100 ms (the longest 106 ms; the shorter"
              + " pauses don't show up in that test); with the workaround, three one-minute runs"
              + " had none.",
          "Only works while the tablet is fairly cool. After about 15 minutes of streaming with"
              + " the GPU at a high clock, the chip reached 57 to 62 °C, one false reading hit"
              + " 119 °C, and the pauses returned: 2 stalls of about 290 ms each in 30 seconds. Nobody"
              + " has measured at what temperature between 40 and 60 °C it starts to fail, and"
              + " that hot result is a single run.\n\n"
              + "This weakens the Wi-Fi chip's own heat protection: a chip that really overheats"
              + " is throttled 28 °C later than stock. Raising the thresholds further would"
              + " remove that protection entirely, since 125 °C is the stock upper limit. The"
              + " firmware can't report its thresholds back, so Ember can only confirm that the"
              + " command was sent.\n\n"
              + "Found and tested on one OPPO Pad Mini, one firmware build (OPD2515_16.0.10.500)"
              + " and one router. It may be a defect of that one unit and may not apply to every"
              + " OPPO Pad Mini, let alone other OPPO, OnePlus or realme devices. Even where it"
              + " happens, the pauses are short enough that you may never notice them unless you"
              + " watch bandwidth while game streaming. This workaround just makes sure they"
              + " aren't an issue.");

  public String id() {
    return "wifi";
  }

  public String title() {
    return "Wi-Fi";
  }

  public String description() {
    return "Three independent fixes for the Wi-Fi 7 radio. Use any combination.";
  }

  public int icon() {
    return R.drawable.op_ic_feature_wifi;
  }

  public List<Fix> fixes() {
    return Arrays.asList(ACCESS, DRIVER, THERMAL);
  }

  public List<DashboardControl> dashboard(Context c, FeatureHost h) throws Exception {
    return WifiDashboard.read(c, h);
  }

  public View createPage(Context c, FeatureHost h) {
    return new Page(c, h, this).view();
  }

  private static final class Page {
    final Context c;
    final FeatureHost h;
    final AndroidAssets assets;
    final CapabilityRepository capability;
    final DriverRepository driver;
    final LinearLayout page, controls;

    Page(Context c, FeatureHost h, Feature feature) {
      this.c = c;
      this.h = h;
      assets = new AndroidAssets(c);
      capability = new CapabilityRepository(h.root());
      driver = new DriverRepository(assets, h.root());
      page = Views.page(c);
      Views.header(page, feature.title(), feature.description(), this::refresh);
      controls = new LinearLayout(c);
      controls.setOrientation(LinearLayout.VERTICAL);
      page.addView(controls);
    }

    View view() {
      View result = Views.scroll(page);
      refresh();
      return result;
    }

    void refresh() {
      h.load("Checking Wi-Fi", () -> WifiStatus.read(h.root(), assets), this::render);
    }

    void change(String title, String explanation, String action, Callable<String> work) {
      h.confirm(
          title,
          explanation,
          action,
          () ->
              h.task(
                  title.replace("?", ""),
                  () -> {
                    work.call();
                    return WifiStatus.read(h.root(), assets);
                  },
                  this::render));
    }

    void render(WifiStatus s) {
      controls.removeAllViews();
      Boolean connected =
          s.connection.equals("Connected")
              ? Boolean.TRUE
              : s.connection.equals("Disconnected") ? Boolean.FALSE : null;
      LinearLayout now = Views.card(controls);
      Views.statusRow(now, "Wi-Fi connection", connected, s.connection);
      Views.caption(
          now,
          "Android's view of the connection. It doesn't show which band or width is in use.");
      if (s.pending) {
        Views.callout(
                controls,
                Views.Tone.DANGER,
                "An interrupted driver change needs attention",
                "A driver operation didn't finish, so the other driver controls are hidden. This"
                    + " can happen if the startup helper is stopped mid-change, for example right"
                    + " after a soft reboot. Ember can finish it without a reboot.");
        Views.primaryButton(
            Views.actions(controls),
            "Finish the interrupted change…",
            () ->
                change(
                    "Finish the interrupted driver change?",
                    "If Ember's record shows the driver had finished loading in this boot and it's"
                        + " still running, only the leftover marker is cleared. Otherwise the stock"
                        + " driver is reloaded and checked. Wi-Fi is then turned on. Keep USB"
                        + " connected.",
                    "Finish",
                    driver::finishInterrupted));
      }

      access(Views.fixCard(controls, ACCESS), s);
      driverCard(Views.fixCard(controls, DRIVER), s);
      thermal(Views.fixCard(controls, THERMAL), s);

      LinearLayout details = Views.card(controls);
      LinearLayout more = Views.disclosure(details, "Technical details", "wifi.details", false);
      Views.caption(more, "Raw configuration and driver state, for troubleshooting.");
      TextView output = Views.output(more, "Not read yet.");
      Views.button(
          Views.actions(more),
          "Read details",
          () ->
              h.task(
                  "Reading Wi-Fi details",
                  () -> capability.inspect() + "\n\n" + driver.inspect(),
                  output::setText));
    }

    void access(LinearLayout card, WifiStatus s) {
      boolean on = s.bands.equals("7"), off = s.bands.equals("3"), native6g = s.bands.equals("native");
      Views.statusRow(
          card,
          "Saved setting",
          (on || native6g) ? Boolean.TRUE : off ? Boolean.FALSE : null,
          native6g
              ? "Native · 6 GHz unrestricted"
              : on ? "ON · 2.4 + 5 + 6 GHz" : off ? "OFF · 2.4 + 5 GHz" : "Unknown");
      Views.caption(
          card,
          native6g
              ? "No BandCapability=3 restriction in WCNSS_qcom_cfg.ini; 6 GHz is already enabled"
                  + " natively on this ROM."
              : "Changes take effect after a reboot.");
      LinearLayout actions = Views.actions(card);
      if (on)
        Views.dangerButton(
            actions,
            "Restore stock bands…",
            () ->
                change(
                    "Restore stock Wi-Fi bands?",
                    "The tablet goes back to 2.4 and 5 GHz after the next reboot. 6 GHz networks"
                        + " will no longer be available.",
                    "Restore",
                    () -> capability.set(false)));
      else if (off)
        Views.primaryButton(
            actions,
            "Turn on Wi-Fi 7 / 6 GHz…",
            () ->
                change(
                    "Turn on Wi-Fi 7 / 6 GHz access?",
                    "Allows the 6 GHz band after the next reboot. The regulatory country setting"
                        + " is not changed.",
                    "Turn on",
                    () -> capability.set(true)));
    }

    void driverCard(LinearLayout card, WifiStatus s) {
      Views.statusRow(card, "Installed", s.installed, s.installed ? "Yes" : "No");
      Views.statusRow(
          card,
          "Running this boot",
          s.load.equals("patched") ? Boolean.TRUE : s.load.equals("stock") ? Boolean.FALSE : null,
          s.load.equals("patched")
              ? "Custom driver"
              : s.load.equals("stock") ? "Stock driver" : "Not verified");
      Views.statusRow(card, "Load at startup", s.startup, s.startup ? "ON" : "OFF");
      if (s.installed)
        Views.statusRow(
            card,
            "Startup helper",
            s.current ? Boolean.TRUE : null,
            s.current ? "Up to date" : "Update available");
      Views.caption(
          card,
          "\"Running\" comes from Ember's own load record for this boot. Another root tool"
              + " could have changed the driver since.");
      if (s.installed && !s.pending && !s.load.equals("patched"))
        Views.caption(
            card,
            "Staged but not loaded yet. Installing doesn't restart Wi-Fi on its own — tap Apply"
                + " now to load it, or it loads at the next soft reboot.");
      if (s.pending) return;
      LinearLayout actions = Views.actions(card);
      if (!s.installed) {
        Views.primaryButton(actions, "Install custom driver…", this::installThenOffer);
        return;
      }
      if (!s.load.equals("patched"))
        Views.primaryButton(actions, s.startup ? "Apply now (staged)…" : "Apply now…", this::apply);
      if (!s.current) Views.button(actions, "Update startup helper…", this::update);
      Views.dangerButton(
          actions,
          "Uninstall…",
          () ->
              change(
                  "Uninstall the custom driver?",
                  "The stock driver is restored and Ember stops loading the custom one at"
                      + " startup. Wi-Fi disconnects for a few seconds.\n\nWi-Fi 7 / 6 GHz access"
                      + " is a separate setting and stays as it is.",
                  "Uninstall",
                  driver::uninstall));
      LinearLayout more = Views.disclosure(card, "More driver options", "wifi.driver.more", false);
      LinearLayout extra = Views.actions(more);
      Views.button(extra, "Reload driver…", this::apply);
      if (s.current) Views.button(extra, "Reinstall startup helper…", this::update);
      if (s.startup)
        Views.button(
            extra,
            "Stop loading at startup…",
            () ->
                change(
                    "Stop loading the custom driver at startup?",
                    "The Wi-Fi helper stops. The driver running now stays until you restore stock"
                        + " or reboot.",
                    "Stop",
                    driver::disable));
    }

    void thermal(LinearLayout card, WifiStatus s) {
      Views.statusRow(
          card,
          "Saved choice",
          s.installed ? s.thermal : null,
          s.installed ? (s.thermal ? "ON · 118 / 125 °C" : "OFF · 90 / 105 °C") : "Not available");
      if (!s.installed) {
        Views.caption(
            card,
            "Install the custom driver first. Its Wi-Fi helper is what re-sends this setting after"
                + " every connection.");
        return;
      }
      if (s.pending) return;
      LinearLayout actions = Views.actions(card);
      if (s.thermal)
        Views.dangerButton(
            actions,
            "Restore stock thresholds…",
            () ->
                change(
                    "Restore stock thermal thresholds?",
                    "The firmware goes back to 90 / 105 °C and Ember stops re-sending the"
                        + " workaround. The short transmit pauses may return.",
                    "Restore",
                    () -> driver.thermal(false)));
      else
        Views.primaryButton(
            actions,
            "Turn on workaround…",
            () ->
                change(
                    "Raise the Wi-Fi thermal thresholds?",
                    "The firmware throttle points go from 90 / 105 °C to 118 / 125 °C and are"
                        + " re-sent after every connection.\n\nThis weakens the chip's own heat"
                        + " protection, and the firmware can't confirm the new values. It only"
                        + " helps while the tablet is fairly cool, and was tested on one tablet;"
                        + " yours may not have the faulty sensor.",
                    "Turn on",
                    () -> driver.thermal(true)));
    }

    /** Stages the driver, then (since staging alone changes nothing visible) offers to load it. */
    void installThenOffer() {
      h.confirm(
          "Install the custom driver?",
          "Ember reads this tablet's own driver, works out the no-multi-link patch for this"
              + " firmware and builds a patched copy, then takes over starting it at boot. If it"
              + " can't find the patch spots cleanly, it stops and changes nothing. A recognized"
              + " older Wi-Fi helper is backed up first.\n\nThis only stages the driver; Wi-Fi isn't"
              + " touched until you load it.",
          "Install",
          () ->
              h.task(
                  "Installing custom driver",
                  () -> {
                    driver.install();
                    return WifiStatus.read(h.root(), assets);
                  },
                  s -> {
                    render(s);
                    h.confirm(
                        "Load the custom driver now?",
                        "The patched driver is staged and its checksum verified, but the running"
                            + " driver is still stock. Loading it now reconnects Wi-Fi for a few"
                            + " seconds. Or skip, and it loads at your next soft reboot.",
                        "Load now",
                        () ->
                            h.task(
                                "Restarting Wi-Fi with the custom driver",
                                () -> {
                                  driver.apply();
                                  return WifiStatus.read(h.root(), assets);
                                },
                                this::render));
                  }));
    }

    void apply() {
      change(
          "Restart Wi-Fi with the custom driver?",
          "Wi-Fi disconnects for a few seconds while the driver reloads. Keep USB connected in"
              + " case you need to recover. Your thermal choice is kept.",
          "Restart Wi-Fi",
          driver::apply);
    }

    void update() {
      change(
          "Update the Wi-Fi startup helper?",
          "Replaces Ember's saved helper with this app's version. Your choices and the running"
              + " driver stay as they are; the new helper runs at the next reboot or driver"
              + " reload.",
          "Update",
          driver::updateBackend);
    }
  }
}
