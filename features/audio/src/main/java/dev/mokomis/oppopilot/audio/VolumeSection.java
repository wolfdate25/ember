// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.audio;

import android.content.Context;
import android.widget.*;
import dev.mokomis.oppopilot.core.*;

/**
 * The two volume-key cards on the Audio page: finer media volume and disabling the Volume-Up key.
 * Both are system_server hooks gated by {@code persist.ember.audio.*} properties (see {@link
 * VolumeRepository}); each toggle saves and reads back, and the card says whether Ember's audio
 * hook has loaded yet, since that decides whether the change is live or waits for a soft reboot.
 */
final class VolumeSection {
  private VolumeSection() {}

  static void add(LinearLayout page, Context c, FeatureHost h) {
    VolumeRepository repo = new VolumeRepository(h.root());
    LinearLayout granular = body(Views.fixCard(page, AudioFeature.GRANULAR), c);
    LinearLayout volup = body(Views.fixCard(page, AudioFeature.VOLUP), c);
    Runnable[] reload = new Runnable[1];
    // The initial read runs on its own thread, not h.task: the page fires several reads at once
    // during createPage and h.task drops all but the first while it's busy, which would leave these
    // cards without their toggle. The toggle's save still goes through h.task (the page is idle by
    // then, so it runs and shows status/errors normally).
    reload[0] =
        () -> {
          loading(granular);
          loading(volup);
          new Thread(
                  () -> {
                    VolumeRepository.State s = null;
                    String error = null;
                    try {
                      s = repo.read();
                    } catch (Exception e) {
                      error = e.getMessage() == null ? e.toString() : e.getMessage();
                    }
                    final VolumeRepository.State state = s;
                    final String err = error;
                    granular.post(
                        () -> {
                          if (state == null) {
                            unavailable(granular, err, reload[0]);
                            unavailable(volup, err, reload[0]);
                          } else {
                            render(granular, state, repo, h, reload[0], true);
                            render(volup, state, repo, h, reload[0], false);
                          }
                        });
                  },
                  "ember-volume-read")
              .start();
        };
    reload[0].run();
  }

  private static void loading(LinearLayout body) {
    body.removeAllViews();
    Views.caption(body, "Reading…");
  }

  private static void unavailable(LinearLayout body, String error, Runnable reload) {
    body.removeAllViews();
    Views.caption(body, "Couldn't read this setting: " + error);
    Views.button(Views.actions(body), "Retry", reload);
  }

  private static LinearLayout body(LinearLayout card, Context c) {
    LinearLayout b = new LinearLayout(c);
    b.setOrientation(LinearLayout.VERTICAL);
    card.addView(b);
    return b;
  }

  private static void render(
      LinearLayout body,
      VolumeRepository.State s,
      VolumeRepository repo,
      FeatureHost h,
      Runnable reload,
      boolean isGranular) {
    body.removeAllViews();
    boolean on = isGranular ? s.granular() : s.volumeUpDisabled();
    String label = isGranular ? "Finer media volume" : "Disable Volume-Up key";
    Views.statusRow(body, label, on, on ? "ON" : "OFF");

    if (!s.hooksKnown)
      Views.callout(
          body,
          Views.Tone.WARNING,
          "Zygisk Next / Vector not detected",
          "This fix runs as a system_server hook through Zygisk Next and Vector. Install Zygisk"
              + " Next and Vector in KernelSU (see Recovery → Setup checklist), enable Ember for"
              + " System Framework in Vector, then soft reboot.");
    else if (s.hooksReady)
      Views.caption(body, "Ember's audio hook is loaded in system_server, so changes apply right away.");
    else
      Views.callout(
          body,
          Views.Tone.WARNING,
          "Audio hook not loaded yet",
          "Make sure Ember is enabled for System Framework in Vector, then do a soft reboot so"
              + " this setting takes effect.");

    Runnable apply =
        () ->
            h.confirm(
                on ? "Turn off " + label + "?" : "Turn on " + label + "?",
                message(isGranular, on, s.hooksReady),
                on ? "Turn off" : "Turn on",
                () ->
                    h.task(
                        (on ? "Turning off " : "Turning on ") + label,
                        () ->
                            isGranular
                                ? repo.setGranular(!on)
                                : repo.setVolumeUpDisabled(!on),
                        r -> {
                          if (!s.hooksReady) h.softRebootPending(label);
                          reload.run();
                        }));
    if (on) Views.button(Views.actions(body), "Turn off…", apply);
    else Views.primaryButton(Views.actions(body), "Turn on…", apply);
  }

  private static String message(boolean isGranular, boolean on, boolean hooksReady) {
    String effect =
        hooksReady
            ? isGranular
                ? on
                    ? "ColorOS's stock volume stepping returns right away."
                    : "The next Volume key press uses the finer step right away."
                : on
                    ? "Volume-Up works normally again right away."
                    : "The Volume-Up key stops responding right away."
            : "It takes effect after a soft reboot, once Ember's audio hook has loaded.";
    if (isGranular) return effect;
    return on
        ? effect
        : effect
            + " Volume-Down and the on-screen slider still work; the quick-settings tile toggles"
            + " the same setting.";
  }
}
