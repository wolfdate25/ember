// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.tools;

import android.content.Context;
import android.view.View;
import android.widget.*;
import dev.mokomis.oppopilot.core.*;
import java.util.*;

/** Optional developer behavior is isolated from normal device tuning and defaults to no change. */
public final class DeveloperFeature implements Feature {
  static final Fix WIRELESS_DEBUG =
      new Fix(
          "developer.adb",
          "Wireless debugging that survives reboots",
          "Android switches wireless debugging off at every boot, so a paired computer can't"
              + " reconnect until you turn it on again by hand.",
          "Wireless debugging (ADB over Wi-Fi) is reset to off whenever the tablet restarts, and"
              + " again when Wi-Fi is reset. Each time, you have to open Developer options and turn"
              + " it back on before a computer you've already paired can connect.",
          "An optional startup helper waits until Wi-Fi is connected after a reboot (in practice,"
              + " after the first unlock) and turns the same Wireless debugging switch back on,"
              + " checking that it stays on. Optionally, Ember's Wi-Fi helper also turns it"
              + " back on after it reloads the driver.",
          "Android's own rules still apply: it only works on Wi-Fi networks you've approved for"
              + " debugging, and only for computers that are already paired. Nothing is paired or"
              + " switched on right now. Behavior at boot hasn't been re-verified since the last"
              + " helper change.");

  public String id() {
    return "developer";
  }

  public String title() {
    return "Developer";
  }

  public String description() {
    return "Optional. Keep wireless debugging available after reboots.";
  }

  public int icon() {
    return R.drawable.op_ic_feature_tools;
  }

  static final Fix DEVELOPER_OPTIONS =
      new Fix(
          "developer.options",
          "Developer options that survive reboots",
          "ColorOS turns Developer options and USB debugging off at every reboot, so each time you"
              + " have to tap Build number again and switch USB debugging back on.",
          "On this firmware both Settings > Developer options (its master switch) and USB debugging"
              + " are reset to off on every boot, including a soft reboot. Until you re-enable"
              + " them by hand, the Developer options menu is hidden and a computer can't connect"
              + " over USB.",
          "An optional startup helper waits for the system after a reboot and turns the same two"
              + " switches back on, checking they stay on. It changes nothing right now.",
          "Android's USB-debugging authorisation still applies: a computer connecting over USB must"
              + " still be approved on the tablet. Nothing is switched on at the moment. Behaviour"
              + " at boot hasn't been re-verified since the last helper change.");

  public List<Fix> fixes() {
    return Arrays.asList(WIRELESS_DEBUG, DEVELOPER_OPTIONS);
  }

  public List<DashboardControl> dashboard(Context c, FeatureHost h) throws Exception {
    return DeveloperDashboard.read(c, h);
  }

  public View createPage(Context c, FeatureHost host) {
    LinearLayout l = Views.page(c);
    DeveloperRepository repo = new DeveloperRepository(new AndroidAssets(c), host.root());
    LinearLayout state = new LinearLayout(c);
    state.setOrientation(LinearLayout.VERTICAL);
    LinearLayout devState = new LinearLayout(c);
    devState.setOrientation(LinearLayout.VERTICAL);
    Runnable[] read = new Runnable[1];
    read[0] =
        () ->
            host.load(
                "Checking wireless debugging",
                () -> DeveloperDashboard.read(c, host),
                controls -> {
                  render(state, controls, repo, host, read[0]);
                  renderDevOptions(devState, controls.get(2), repo, host, read[0]);
                });
    Views.header(l, title(), description(), read[0]);
    LinearLayout card = Views.fixCard(l, WIRELESS_DEBUG);
    card.addView(state);
    LinearLayout devCard = Views.fixCard(l, DEVELOPER_OPTIONS);
    devCard.addView(devState);

    LinearLayout details = Views.card(l);
    LinearLayout more = Views.disclosure(details, "Technical details", "developer.details", false);
    TextView output = Views.output(more, "Not read yet.");
    Views.button(
        Views.actions(more),
        "Read details",
        () -> host.task("Reading helper status", repo::inspect, output::setText));
    read[0].run();
    return Views.scroll(l);
  }

  private static void renderDevOptions(
      LinearLayout state,
      DashboardControl control,
      DeveloperRepository repo,
      FeatureHost h,
      Runnable refresh) {
    state.removeAllViews();
    boolean on = Boolean.TRUE.equals(control.enabled);
    Views.statusRow(state, "Turn them back on after a reboot", on, on ? "ON" : "OFF");
    Views.caption(state, control.status + ".");
    Views.button(
        Views.actions(state),
        on ? "Turn off…" : "Turn on…",
        () ->
            h.confirm(
                on
                    ? "Stop restoring Developer options at boot?"
                    : "Keep Developer options after reboots?",
                on ? control.offMessage : control.onMessage,
                on ? "Turn off" : "Turn on",
                () ->
                    h.task(
                        on ? "Removing developer-options helper" : "Installing developer-options helper",
                        () -> repo.configureDevOptions(!on),
                        r -> refresh.run())));
  }

  private static void render(
      LinearLayout state,
      List<DashboardControl> controls,
      DeveloperRepository repo,
      FeatureHost h,
      Runnable refresh) {
    state.removeAllViews();
    boolean boot = Boolean.TRUE.equals(controls.get(0).enabled);
    boolean reset = Boolean.TRUE.equals(controls.get(1).enabled);

    Views.heading(state, "After a reboot");
    Views.statusRow(state, "Turn wireless debugging back on", boot, boot ? "ON" : "OFF");
    Views.button(
        Views.actions(state),
        boot ? "Turn off…" : "Turn on…",
        () ->
            h.confirm(
                boot ? "Stop restoring debugging at boot?" : "Restore debugging after reboots?",
                boot
                    ? "The startup helper is backed up and removed, and any copy waiting for Wi-Fi"
                        + " is stopped. The current Wireless debugging switch stays as it is."
                    : "Any older helper is backed up and Ember's helper is installed. It turns"
                        + " wireless debugging on after Wi-Fi connects on future boots. The"
                        + " current switch isn't changed now.",
                boot ? "Turn off" : "Turn on",
                () ->
                    h.task(
                        boot ? "Removing debugging helper" : "Installing debugging helper",
                        () -> repo.configure(!boot),
                        r -> refresh.run())));

    Views.divider(state);
    Views.heading(state, "After the Wi-Fi driver reloads");
    Views.statusRow(state, "Turn wireless debugging back on", reset, reset ? "ON" : "OFF");
    Views.caption(state, "Needs the custom Wi-Fi driver from the Wi-Fi page.");
    Views.button(
        Views.actions(state),
        reset ? "Turn off…" : "Turn on…",
        () ->
            h.confirm(
                reset
                    ? "Stop restoring debugging after Wi-Fi reloads?"
                    : "Restore debugging after Wi-Fi reloads?",
                reset
                    ? "The Wi-Fi helper stops turning wireless debugging back on."
                    : "The Wi-Fi helper turns wireless debugging back on after it reloads the"
                        + " driver. Android's approved-network rules still apply.",
                reset ? "Turn off" : "Turn on",
                () ->
                    h.task(
                        "Saving Wi-Fi debugging choice",
                        () -> repo.keepAfterReset(!reset),
                        r -> refresh.run())));
  }
}
