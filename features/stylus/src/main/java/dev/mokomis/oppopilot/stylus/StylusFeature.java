// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.stylus;

import android.content.Context;
import android.view.View;
import android.widget.*;
import dev.mokomis.oppopilot.core.*;
import java.util.*;

public final class StylusFeature implements Feature {
  public static final Fix STYLUS_APPS =
      new Fix(
          "stylus.apps",
          "Low-latency stylus per app",
          "ColorOS gives its stock Notes app lower touch-IC pen lock threshold, dedicated palm"
              + " rejection, 120 Hz refresh and a VRR VSync phase offset that unlisted note apps"
              + " do not receive.",
          "By default the Goodix GT9966 touch firmware applies pen_sensitive_level=255 and"
              + " set_package_type=0 to unlisted apps, and ColorOS may drop them to 60 Hz without"
              + " VRR VSync phase shifting. Stock Notes runs with pen_sensitive_level=3,"
              + " set_package_type=40960, 120 Hz and VSync offset (-2.0 / +2.0).",
          "For each app you switch on in Apps, Ember adds it to a dedicated block in"
              + " /data/oplus/os/effecttouch/sys_touch_scene_config.xml (preserving the original"
              + " file for restore) and reloads com.oplus.gesture, sets a 120 Hz refresh rule if"
              + " still Adaptive, and enables Ember's system_server hook to apply the stock Notes"
              + " VRR VSync phase offset whenever that app is in the foreground.",
          "Third-party app processes are never injected, so anti-tamper apps (such as PairIP)"
              + " stay safe. Touch-IC changes apply immediately without a reboot; the VRR VSync"
              + " offset requires Zygisk Next and Vector (with Ember enabled for System Framework)"
              + " and one soft reboot to load. App-internal stroke prediction (stock Notes's 36 ms"
              + " ONNX predictor) cannot be injected by the OS.");

  public static final Fix UAH_BOOST =
      new Fix(
          "stylus.uah",
          "Stylus CPU/GPU scheduler boost (UAH 157)",
          "Brief pauses between strokes can let CPU/GPU clocks idle down, causing minor frame"
              + " drops on the first stroke or on heavy canvases.",
          "ColorOS stock Notes calls UAHResClient.acquireEvent(157, 10000 ms) on stylus"
              + " ACTION_DOWN and releases it on ACTION_UP to keep clocks and UX thread priority"
              + " elevated while writing.",
          "When enabled, Ember's system_server hook watches stylus down/up events strictly inside"
              + " apps with Stylus enabled in Apps, acquiring UAH event 157 on pen down and"
              + " releasing it on pen lift or app switch.",
          "Requires Zygisk Next and Vector (with Ember enabled for System Framework) and one soft"
              + " reboot to load. Applies only to apps enabled in the Stylus whitelist; other apps"
              + " are unaffected. Slightly increases power draw and warmth during long writing"
              + " sessions.");

  public String id() {
    return "stylus";
  }

  public String title() {
    return "Stylus";
  }

  public String description() {
    return "Stock Notes touch sensitivity, VRR VSync offset and optional UAH 157 boost for"
        + " third-party note apps.";
  }

  public int icon() {
    return R.drawable.op_ic_feature_stylus;
  }

  public List<Fix> fixes() {
    return Arrays.asList(STYLUS_APPS, UAH_BOOST);
  }

  public List<DashboardControl> dashboard(Context c, FeatureHost h) throws Exception {
    StylusRepository repo = new StylusRepository(h.root());
    StylusRepository.GlobalState st = repo.readGlobalState();
    return Arrays.asList(
        DashboardControl.link(
                "Stylus low-latency apps",
                st.whitelistedCount == 0
                    ? "Switched on per app; choose note or drawing apps."
                    : st.whitelistedCount + " app(s) enabled for stock-Notes touch & VSync offset.",
                "apps")
            .fixes(STYLUS_APPS),
        new DashboardControl(
                "Stylus UAH boost",
                "Boosts CPU/GPU clocks (UAH 157) only in Stylus-enabled apps",
                !st.uahBoost
                    ? "OFF"
                    : st.hooksReady
                        ? "ON"
                        : !st.hooksKnown ? "Saved · needs Zygisk Next + Vector" : "Saved · needs soft reboot",
                st.uahBoost,
                "stylus",
                "Ember will acquire UAH event 157 on stylus touch only inside apps with Stylus"
                    + " enabled, and release it on pen lift or app switch. Requires Zygisk Next and"
                    + " Vector (Ember enabled for System Framework).",
                "Stops acquiring UAH event 157 during stylus strokes.",
                repo::setUahBoost)
            .fixes(UAH_BOOST));
  }

  public View createPage(Context c, FeatureHost h) {
    LinearLayout l = Views.page(c);
    StylusRepository repo = new StylusRepository(h.root());
    LinearLayout appsState = new LinearLayout(c);
    appsState.setOrientation(LinearLayout.VERTICAL);
    LinearLayout uahState = new LinearLayout(c);
    uahState.setOrientation(LinearLayout.VERTICAL);

    Runnable[] reloadRef = new Runnable[1];

    Runnable reload =
        () ->
            h.load(
                "Reading stylus settings",
                repo::readGlobalState,
                st -> {
                  appsState.removeAllViews();
                  Views.statusRow(
                      appsState,
                      "Whitelisted apps",
                      null,
                      st.whitelistedCount == 0 ? "None" : st.whitelistedCount + " enabled");
                  Views.statusRow(
                      appsState,
                      "Touch scene config",
                      null,
                      st.hasBackup ? "Ember override (backup saved)" : "Stock");
                  Views.statusRow(
                      appsState,
                      "System Framework hook (VRR / UAH)",
                      st.hooksReady ? Boolean.TRUE : Boolean.FALSE,
                      st.hooksReady
                          ? "Loaded"
                          : !st.hooksKnown
                              ? "Zygisk Next / Vector not detected"
                              : "Not loaded (enable Ember in Vector & soft reboot)");
                  if (!st.hooksReady) {
                    Views.callout(
                        appsState,
                        Views.Tone.WARNING,
                        !st.hooksKnown
                            ? "Zygisk Next / Vector not detected"
                            : "Stylus hook not loaded yet",
                        "Touch-IC config still applies without Vector, but VRR VSync offset and"
                            + " UAH 157 boost require Zygisk Next and Vector with Ember enabled for"
                            + " System Framework, followed by a soft reboot.");
                  }

                  uahState.removeAllViews();
                  Views.statusRow(
                      uahState,
                      "UAH event 157 boost (Stylus-enabled apps only)",
                      null,
                      st.uahBoost ? "ON" : "OFF");
                  LinearLayout uahActions = Views.actions(uahState);
                  if (st.uahBoost) {
                    Views.dangerButton(
                        uahActions,
                        "Turn off",
                        () ->
                            h.confirm(
                                "Turn off stylus UAH boost?",
                                "Ember will stop acquiring UAH event 157 on stylus strokes.",
                                "Turn off",
                                () ->
                                    h.task(
                                        "Disabling stylus UAH boost",
                                        () -> {
                                          repo.setUahBoost(false);
                                          return null;
                                        },
                                        ok -> {
                                          reloadRef[0].run();
                                          h.message("Stylus UAH boost turned off.");
                                        })));
                  } else {
                    Views.primaryButton(
                        uahActions,
                        "Turn on",
                        () ->
                            h.confirm(
                                "Turn on stylus UAH boost?",
                                "Ember will boost CPU/GPU clocks (UAH 157) only while your stylus"
                                    + " touches an app with Stylus enabled, and release on lift."
                                    + " Uses slightly more battery while writing.",
                                "Turn on",
                                () ->
                                    h.task(
                                        "Enabling stylus UAH boost",
                                        () -> {
                                          repo.setUahBoost(true);
                                          return null;
                                        },
                                        ok -> {
                                          reloadRef[0].run();
                                          h.message(
                                              "Stylus UAH boost turned on. Takes effect once"
                                                  + " Ember's stylus hook is loaded.");
                                        })));
                  }
                });
    reloadRef[0] = reload;

    Views.header(l, title(), description(), reload);

    LinearLayout appsCard = Views.fixCard(l, STYLUS_APPS);
    appsCard.addView(appsState);
    LinearLayout appActions = Views.actions(appsCard);
    Views.primaryButton(appActions, "Choose apps", () -> h.openFeature("apps"));
    Views.dangerButton(
        appActions,
        "Restore original touch config",
        () ->
            h.confirm(
                "Restore original touch scene config?",
                "Restores the backed-up sys_touch_scene_config.xml, clears all Ember stylus"
                    + " whitelist entries, and restarts com.oplus.gesture.",
                "Restore",
                () ->
                    h.task(
                        "Restoring original touch config",
                        () -> {
                          repo.restoreStock();
                          return null;
                        },
                        ok -> {
                          reload.run();
                          h.message("Original touch scene config restored.");
                        })));

    LinearLayout uahCard = Views.fixCard(l, UAH_BOOST);
    uahCard.addView(uahState);

    reload.run();
    return Views.scroll(l);
  }
}
