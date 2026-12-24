// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.controller;

import android.content.Context;
import android.os.*;
import android.view.*;
import android.widget.*;
import dev.mokomis.oppopilot.core.*;
import java.util.*;

public final class ControllerFeature implements Feature {
  static final Fix RUMBLE =
      new Fix(
          "controller.rumble",
          "Kishi rumble (Rumblebridge)",
          "Android sees the Razer Kishi V3 Pro as a gamepad with no rumble motors, so games can't"
              + " make it vibrate.",
          "The Kishi's haptics sit on a separate USB interface that speaks Razer's own protocol."
              + " Android doesn't know about it, so when a game asks the controller to vibrate,"
              + " nothing happens.",
          "Rumblebridge is a small native service that starts at boot. It mirrors the Kishi onto a"
              + " virtual gamepad that does support rumble, and plays any rumble sent to that"
              + " gamepad on the Kishi's haptics interface. The virtual gamepad also stays while"
              + " the Kishi sleeps, so games don't see it disconnect and reconnect.",
          "Razer's own app and Rumblebridge can't share the haptics interface; use the hand-over"
              + " buttons below to switch. Physical vibration with Ember's build of the service"
              + " hasn't been checked on real hardware yet.");

  public String id() {
    return "controller";
  }

  public String title() {
    return "Controller";
  }

  public String description() {
    return "Rumble for the Razer Kishi V3 Pro, and hand-over to Razer's app.";
  }

  public int icon() {
    return R.drawable.op_ic_feature_controller;
  }

  public List<Fix> fixes() {
    return Collections.singletonList(RUMBLE);
  }

  public List<DashboardControl> dashboard(Context c, FeatureHost h) throws Exception {
    return ControllerDashboard.read(c, h);
  }

  public View createPage(Context c, FeatureHost h) {
    return new Page(c, h, this).view();
  }

  private static final class Page {
    final Context c;
    final FeatureHost h;
    final ControllerRepository repo;
    final ControllerClient client;
    final LinearLayout page, status, settings;

    Page(Context c, FeatureHost h, Feature feature) {
      this.c = c;
      this.h = h;
      repo = new ControllerRepository(new AndroidAssets(c), h.root());
      client = new ControllerClient(h.root());
      page = Views.page(c);
      Views.header(page, feature.title(), feature.description(), this::refresh);

      Views.callout(
          page,
          Views.Tone.INFO,
          "You may not need Rumblebridge",
          "Switching the Kishi to XInput mode (Auto XInput Mode off in Razer Nexus) makes it an"
              + " Xbox-style pad, but this tablet's kernel has no Xbox-pad rumble"
              + " (CONFIG_JOYSTICK_XPAD_FF), so Android still finds no motors. Moonlight and its"
              + " forks, such as Artemis and Artemide, get around that with their own driver:"
              + " turn on \"Xbox 360/One USB gamepad driver\" and \"Override native Xbox gamepad"
              + " support\" in their settings. That needs no root; a user reports it works, but"
              + " it hasn't been tested here. Rumblebridge is for apps without their own"
              + " controller driver, and needs the Kishi in HID mode.");

      LinearLayout card = Views.fixCard(page, RUMBLE);
      status = new LinearLayout(c);
      status.setOrientation(LinearLayout.VERTICAL);
      card.addView(status);
      LinearLayout service =
          Views.disclosure(card, "Manage the service", "controller.service", false);
      Views.caption(
          service,
          "Install sets up Ember's copy and backs up the old Rumblebridge startup entry and"
              + " settings. The running service is only replaced when you press Start or reboot.");
      LinearLayout a = Views.actions(service);
      Views.button(
          a,
          "Install…",
          () ->
              run(
                  "Install the controller service?",
                  "The old startup entry and settings are backed up and Ember's service is"
                      + " prepared. The service that's running now keeps running until you press"
                      + " Start or reboot. Your Punktfunk client is not affected.",
                  "Install",
                  repo::install));
      Views.button(
          a,
          "Update…",
          () ->
              run(
                  "Update the controller service?",
                  "This app's version is prepared; your settings and the running service stay as"
                      + " they are. Press Start afterwards to switch to it.",
                  "Update",
                  repo::update));
      LinearLayout b = Views.actions(service);
      Views.primaryButton(
          b,
          "Start…",
          () ->
              run(
                  "Start the controller service?",
                  "Any running copy is stopped and Ember's service starts. The virtual"
                      + " controller disappears for a moment, so reopen games if they lose it.",
                  "Start",
                  repo::start));
      Views.button(
          b,
          "Stop…",
          () ->
              run(
                  "Stop the controller service?",
                  "The Kishi is released and the service won't start at boot.",
                  "Stop",
                  repo::stopService));
      Views.dangerButton(
          Views.actions(service),
          "Uninstall…",
          () ->
              run(
                  "Uninstall the controller service?",
                  "Ember's service is stopped and removed. Its settings and the backup of the"
                      + " original startup entry are kept for recovery.",
                  "Uninstall",
                  repo::uninstall));

      LinearLayout tuning = Views.card(page);
      Views.title(tuning, "Rumble feel");
      Views.body(
          tuning, "Changes are sent to the running service and saved as soon as you let go.");
      settings = new LinearLayout(c);
      settings.setOrientation(LinearLayout.VERTICAL);
      tuning.addView(settings);

      LinearLayout razer = Views.card(page);
      Views.title(razer, "Use Razer's app instead");
      Views.body(
          razer,
          "Only one of Rumblebridge and Razer's own app can drive the Kishi's haptics. Hand over"
              + " to use Razer's app; take back to return rumble to games.");
      LinearLayout r = Views.actions(razer);
      Views.button(
          r,
          "Hand over to Razer…",
          () ->
              run(
                  "Hand the Kishi to Razer's app?",
                  "Rumblebridge releases the controller and Razer's app is enabled.",
                  "Hand over",
                  () -> client.set("razer_app", 1)));
      Views.button(
          r,
          "Take back…",
          () ->
              run(
                  "Take the Kishi back?",
                  "Razer's app is disabled and Rumblebridge takes the controller again. If rumble"
                      + " stays silent, unplug and reconnect the Kishi.",
                  "Take back",
                  () -> client.set("razer_app", 0)));

      LinearLayout test = Views.card(page);
      Views.title(test, "Test rumble");
      Views.body(
          test,
          "Sends a short pulse to the Kishi. Hold it: Ember can only tell that the pulse was"
              + " sent, not that you felt it.");
      Views.caption(
          test,
          "Test like a game asks Android to rumble the controller, exactly as a game does. If"
              + " you feel it, games will rumble too. If you don't, try Test the service only: it"
              + " skips Android and goes straight to Rumblebridge. If only that one works,"
              + " restart the service or reconnect the Kishi.");
      LinearLayout t = Views.actions(test);
      Views.primaryButton(
          t,
          "Test like a game",
          () ->
              h.task(
                  "Sending test rumble",
                  () -> {
                    for (int id : InputDevice.getDeviceIds()) {
                      InputDevice d = InputDevice.getDevice(id);
                      if (d != null
                          && (d.getSources() & InputDevice.SOURCE_GAMEPAD)
                              == InputDevice.SOURCE_GAMEPAD) {
                        VibratorManager vm = d.getVibratorManager();
                        if (vm.getVibratorIds().length > 0) {
                          vm.getDefaultVibrator()
                              .vibrate(VibrationEffect.createOneShot(250, 128));
                          return "Pulse sent to " + d.getName() + ", the way a game would.";
                        }
                      }
                    }
                    return "Android sees no controller that can rumble, so games can't either."
                        + " Check that the service is running and the Kishi is plugged in.";
                  },
                  h::message));
      Views.button(
          t,
          "Test the service only",
          () ->
              h.task(
                  "Sending test rumble",
                  () -> {
                    // The pulse itself is fire-and-forget UDP, so ask first whether anyone is
                    // listening; otherwise a stopped service would still read as "sent".
                    try {
                      client.query();
                    } catch (Exception e) {
                      return "Rumblebridge isn't answering, so nothing was sent. Start it under"
                          + " Manage the service.";
                    }
                    client.testRumble();
                    return "Pulse sent straight to Rumblebridge.";
                  },
                  h::message));

      LinearLayout standalone = Views.card(page);
      Views.title(standalone, "Rumblebridge on its own");
      Views.body(
          standalone,
          "Ember's service is adapted from Rumblebridge, which is open source (MIT). Its own app"
              + " is a control panel that shows the service's status and has the same rumble"
              + " settings and tests. Installing Ember's service takes over Rumblebridge's"
              + " startup entry, so run one service or the other, not both.");
      Views.button(
          Views.actions(standalone),
          "Open Rumblebridge on GitHub",
          () -> Views.openLink(c, "https://github.com/Mokomis/rumblebridge"));
    }

    View view() {
      View v = Views.scroll(page);
      refresh();
      return v;
    }

    void run(
        String title, String message, String action, java.util.concurrent.Callable<String> work) {
      h.confirm(
          title,
          message,
          action,
          () ->
              h.task(
                  title.replace("?", ""),
                  () -> {
                    work.call();
                    return read();
                  },
                  this::render));
    }

    void refresh() {
      h.load("Checking the controller service", this::read, this::render);
    }

    String read() throws Exception {
      String reply;
      try {
        reply = client.query();
      } catch (Exception e) {
        reply = "";
      }
      return repo.inspect() + "\n" + reply;
    }

    void render(String reply) {
      status.removeAllViews();
      Map<String, String> values = new HashMap<>();
      for (String word : reply.split("\\s+")) {
        String[] pair = word.split("=", 2);
        if (pair.length == 2) values.put(pair[0], pair[1]);
      }
      boolean installed = reply.contains("Managed daemon installed");
      boolean responding = values.containsKey("state");
      Views.statusRow(status, "Installed", installed, installed ? "Yes" : "No");
      Views.statusRow(status, "Service", responding, responding ? "Responding" : "Not responding");
      if (responding) {
        String state = values.get("state");
        Views.statusRow(
            status,
            "Kishi",
            state.equals("attached") ? Boolean.TRUE : null,
            state.equals("waiting")
                ? "Not connected"
                : state.equals("attached")
                    ? "Connected · ready"
                    : state.equals("held")
                        ? "Asleep · gamepad kept"
                        : state.equals("razer") ? "Handed to Razer" : state);
        Views.caption(
            status,
            "Rumble requests: "
                + values.getOrDefault("requests", "0")
                + " · Frames acknowledged: "
                + values.getOrDefault("replies", "0")
                + " of "
                + values.getOrDefault("frames", "0"));
      }
      for (String line : reply.split("\n"))
        if (line.contains("Legacy") || line.contains("disabled")) Views.caption(status, line);
      showSettings(values);
    }

    void showSettings(Map<String, String> raw) {
      settings.removeAllViews();
      Map<String, Integer> values = new HashMap<>();
      for (Map.Entry<String, String> e : raw.entrySet())
        try {
          values.put(e.getKey(), Integer.parseInt(e.getValue()));
        } catch (NumberFormatException ignored) {
        }
      if (!values.containsKey("strength")) {
        Views.caption(settings, "Start the service to adjust rumble.");
        return;
      }
      boolean on = values.getOrDefault("enabled", 1) == 1;
      Views.statusRow(settings, "Rumble", on, on ? "ON" : "Muted");
      String[] keys = {"strength", "curve100", "heavy", "light", "heavy_freq", "light_freq"};
      String[] labels = {
        "Overall strength",
        "Boost for faint effects",
        "Heavy motor",
        "Light motor",
        "Heavy motor frequency",
        "Light motor frequency"
      };
      String[] units = {"%", "", "%", "%", "", ""};
      for (int i = 0; i < keys.length; i++) {
        String key = keys[i];
        if (!values.containsKey(key)) continue;
        int min = key.equals("curve100") ? 30 : 0;
        int max = key.equals("curve100") ? 200 : key.endsWith("freq") ? 127 : 100;
        String label = labels[i], unit = units[i];
        java.util.function.IntFunction<String> shown =
            v ->
                label
                    + ": "
                    + (key.equals("curve100") ? String.format(Locale.US, "%.2f×", v / 100.0) : v)
                    + unit;
        TextView name = Views.body(settings, shown.apply(values.get(key)));
        name.setPadding(0, Views.dp(c, 10), 0, 0);
        SeekBar bar = new SeekBar(c);
        bar.setMax(max - min);
        bar.setProgress(values.get(key) - min);
        bar.setContentDescription(label);
        bar.setMinimumHeight(Views.dp(c, 40));
        settings.addView(bar);
        bar.setOnSeekBarChangeListener(
            new SeekBar.OnSeekBarChangeListener() {
              public void onProgressChanged(SeekBar b, int p, boolean user) {
                name.setText(shown.apply(p + min));
              }

              public void onStartTrackingTouch(SeekBar b) {}

              public void onStopTrackingTouch(SeekBar b) {
                h.task(
                    "Saving " + label.toLowerCase(Locale.ROOT),
                    () -> client.set(key, b.getProgress() + min),
                    r -> {});
              }
            });
      }
      Views.button(
          Views.actions(settings),
          on ? "Mute rumble" : "Unmute rumble",
          () ->
              h.task(
                  on ? "Muting rumble" : "Unmuting rumble",
                  () -> {
                    client.set("enabled", on ? 0 : 1);
                    return read();
                  },
                  this::render));
    }
  }
}
