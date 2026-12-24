// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.gpu;

import android.content.Context;
import android.view.View;
import android.widget.*;
import dev.mokomis.oppopilot.core.*;
import java.util.*;

public final class GpuFeature implements Feature {
  static final Fix FLOOR =
      new Fix(
          "gpu.floor",
          "GPU clock floor",
          "Between frames the GPU slows down and powers off, so each new frame starts on a cold"
              + " GPU.",
          "To save power, the Adreno GPU lowers its clock when it's lightly loaded and fully"
              + " powers down between frames (inter-frame power collapse, IFPC). Every frame then"
              + " starts by waking it and ramping the clock back up. For work that has to finish"
              + " on a tight, regular schedule, such as decoding a game stream at 144 Hz, that"
              + " ramp-up can add uneven frame times.",
          "Sets a minimum GPU clock (1025, 1150 or 1225 MHz) and turns IFPC off, so the GPU stays"
              + " awake and already fast when the next frame arrives. Every write is read back and"
              + " rolled back if it doesn't match, and the original values are saved. Manual"
              + " settings reset at reboot unless you choose to apply them at startup.",
          "Increases heat and battery use in every app, not just games. It doesn't raise the"
              + " maximum clock or help video decoding hardware, and the firmware's thermal"
              + " protection stays active. No latency improvement has been measured on this"
              + " tablet yet, so treat it as an experiment.");

  private static final int[] FLOORS = {1025, 1150, 1225};

  public String id() {
    return "gpu";
  }

  public String title() {
    return "GPU";
  }

  public String description() {
    return "Keep the graphics processor awake and clocked up for steadier frame times.";
  }

  public int icon() {
    return R.drawable.op_ic_feature_gpu;
  }

  public List<Fix> fixes() {
    return Collections.singletonList(FLOOR);
  }

  public List<DashboardControl> dashboard(Context c, FeatureHost h) throws Exception {
    return GpuDashboard.read(c, h);
  }

  public View createPage(Context c, FeatureHost h) {
    LinearLayout l = Views.page(c);
    GpuRepository repo = new GpuRepository(h.root(), new AndroidAssets(c));
    LinearLayout body = new LinearLayout(c);
    body.setOrientation(LinearLayout.VERTICAL);
    Runnable[] refresh = new Runnable[1];
    refresh[0] =
        () ->
            h.load(
                "Reading GPU state",
                () -> new State(repo.inspect(), repo.startupEnabled()),
                s -> render(body, s, repo, h, refresh[0]));
    Views.header(l, title(), description(), refresh[0]);
    l.addView(body);
    refresh[0].run();
    return Views.scroll(l);
  }

  /** Parsed read-only snapshot; raw text is kept for the details box. */
  private static final class State {
    final String raw;
    final int floor;
    final String ifpc;
    final boolean startup;

    State(String raw, boolean startup) {
      this.raw = raw;
      this.startup = startup;
      int f = Integer.MIN_VALUE;
      String i = "?";
      for (String line : raw.split("\n")) {
        if (line.startsWith("Floor MHz:"))
          try {
            f = Integer.parseInt(line.substring(10).trim());
          } catch (NumberFormatException ignored) {
          }
        if (line.startsWith("IFPC:")) i = line.substring(5).trim();
      }
      floor = f;
      ifpc = i;
    }
  }

  private void render(
      LinearLayout body, State s, GpuRepository repo, FeatureHost h, Runnable refresh) {
    body.removeAllViews();
    LinearLayout card = Views.fixCard(body, FLOOR);
    boolean known = s.floor != Integer.MIN_VALUE;
    boolean stock = s.floor == -1;
    Views.statusRow(
        card,
        "Minimum clock",
        known ? !stock : null,
        !known ? "Unknown" : stock ? "OFF · automatic" : "ON · " + s.floor + " MHz");
    Views.statusRow(
        card,
        "Power collapse between frames",
        s.ifpc.equals("0") ? Boolean.TRUE : s.ifpc.equals("1") ? Boolean.FALSE : null,
        s.ifpc.equals("0") ? "Disabled" : s.ifpc.equals("1") ? "Stock (enabled)" : "Unknown");
    Views.caption(card, "Choose a floor. Higher floors use more power and run hotter.");
    LinearLayout choices = Views.actions(card);
    for (int mhz : FLOORS) {
      String label = mhz + " MHz" + (mhz == 1225 ? " (max)" : "");
      Runnable pick =
          () ->
              h.confirm(
                  "Set a " + mhz + " MHz GPU floor?",
                  (mhz == 1225
                          ? "1225 MHz is the GPU's maximum stock clock. Holding it can cause"
                              + " considerable heat and throttling.\n\n"
                          : "")
                      + "Applies to every app and turns off power collapse between frames until"
                      + " you restore stock or reboot.",
                  "Set " + mhz + " MHz",
                  () -> h.task("Setting GPU floor", () -> repo.set(mhz), r -> refresh.run()));
      if (mhz == s.floor) Views.primaryButton(choices, "✓ " + label, pick);
      else Views.button(choices, label, pick);
    }
    if (!stock && known)
      Views.dangerButton(
          Views.actions(card),
          "Restore stock GPU…",
          () ->
              h.confirm(
                  "Restore stock GPU behavior?",
                  "The GPU goes back to automatic clocks with power collapse enabled. Ember's"
                      + " apply-at-startup setting is turned off too.",
                  "Restore",
                  () -> h.task("Restoring stock GPU", () -> repo.set(-1), r -> refresh.run())));

    Views.divider(card);
    Views.heading(card, "Apply at startup");
    Views.statusRow(card, "Reapply the floor after reboot", s.startup, s.startup ? "ON" : "OFF");
    Views.caption(
        card,
        "Optional. Uses whatever floor is set when you turn it on. Turn off the old GPU app's"
            + " startup option first.");
    LinearLayout startup = Views.actions(card);
    if (s.startup)
      Views.button(
          startup,
          "Stop applying at startup…",
          () ->
              h.confirm(
                  "Stop applying the GPU floor at startup?",
                  "Only Ember's startup helper is removed. The current GPU settings stay until"
                      + " you restore stock or reboot.",
                  "Stop",
                  () ->
                      h.task(
                          "Turning off GPU startup",
                          () -> repo.configureStartup(false),
                          r -> refresh.run())));
    else if (!stock && known)
      Views.button(
          startup,
          "Apply " + s.floor + " MHz at startup…",
          () ->
              h.confirm(
                  "Apply " + s.floor + " MHz after every reboot?",
                  "The floor is reapplied to all apps after future boots, with the same heat and"
                      + " battery cost. Nothing is rebooted now.",
                  "Turn on",
                  () ->
                      h.task(
                          "Turning on GPU startup",
                          () -> repo.configureStartup(true),
                          r -> refresh.run())));

    Views.callout(
        body,
        Views.Tone.INFO,
        "The old \"only while streaming\" watcher isn't included",
        "The previous GPU app's background watcher was unreliable, so Ember doesn't switch the"
            + " floor on and off by itself. Turn the old watcher off before using these controls.");
    LinearLayout details = Views.card(body);
    LinearLayout more = Views.disclosure(details, "Technical details", "gpu.details", false);
    Views.output(more, s.raw.trim());
  }
}
