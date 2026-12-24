// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.audio;

import dev.mokomis.oppopilot.core.*;
import java.util.*;

/**
 * Reads and writes the two system_server audio settings — granular media-volume steps and the
 * Volume-Up key suppressor — as root-set {@code persist.ember.audio.*} properties. The hooks in
 * {@code hook/AudioModuleEntry} read these live, so a change applies as soon as those hooks have
 * loaded; before then (a fresh install, or after re-rooting) it needs one soft reboot to load them.
 * Every write is read back and the previous value restored if the readback differs. Shared by the
 * Audio page and the quick-settings tile, so both show and change the same state.
 */
public final class VolumeRepository {
  private final RootExecutor root;

  public VolumeRepository(RootExecutor root) {
    this.root = root;
  }

  public static final class State {
    public final int steps, volup;

    /** Whether Ember's audio hooks logged "ready" since the last soft reboot. */
    public final boolean hooksReady;

    /** Whether the hook-ready log could be read at all (false when Vector couldn't be asked). */
    public final boolean hooksKnown;

    State(int steps, int volup, boolean hooksReady, boolean hooksKnown) {
      this.steps = steps;
      this.volup = volup;
      this.hooksReady = hooksReady;
      this.hooksKnown = hooksKnown;
    }

    public boolean granular() {
      return steps > 0;
    }

    public boolean volumeUpDisabled() {
      return volup == 1;
    }
  }

  public State read() throws Exception {
    VectorCli.Snapshot snap = VectorCli.cached(root);
    if (snap != null) {
      String out =
          root.run(
              Shell.guard()
                  + "getprop | grep '^\\["
                  + AudioSettings.PREFIX.replace(".", "\\.")
                  + "' || true\n");
      Map<String, String> raw = AudioSettings.parseGetprop(out);
      int steps = AudioSettings.value(AudioSettings.STEPS, raw.get(AudioSettings.STEPS));
      int volup = AudioSettings.value(AudioSettings.VOLUP, raw.get(AudioSettings.VOLUP));
      boolean ready = snap.hasLog("Ember audio hooks ready in system");
      return new State(steps, volup, ready, snap.daemonPresent);
    }
    return parse(
        root.run(
            Shell.guard()
                + VectorCli.SHELL_HELPER
                + "echo @@props\n"
                + "getprop | grep '^\\["
                + AudioSettings.PREFIX.replace(".", "\\.")
                + "' || true\n"
                + "echo @@log\n"
                + "vcli log cat | grep -c 'Ember audio hooks ready in system' || true\n"));
  }

  static State parse(String out) {
    Map<String, List<String>> s = VectorCli.sections(out);
    Map<String, String> raw =
        AudioSettings.parseGetprop(String.join("\n", s.getOrDefault("props", List.of())));
    int steps = AudioSettings.value(AudioSettings.STEPS, raw.get(AudioSettings.STEPS));
    int volup = AudioSettings.value(AudioSettings.VOLUP, raw.get(AudioSettings.VOLUP));
    List<String> log = s.get("log");
    boolean known = log != null && !log.isEmpty();
    boolean ready = false;
    if (known)
      try {
        ready = Integer.parseInt(log.get(0).trim()) > 0;
      } catch (NumberFormatException e) {
        known = false;
      }
    return new State(steps, volup, ready, known);
  }

  /** Granular volume on (100 presses across the range) or off (ColorOS's stock stepping). */
  public String setGranular(boolean on) throws Exception {
    return set(AudioSettings.STEPS, on ? AudioSettings.GRANULAR_STEPS : 0);
  }

  /** Drop the Volume-Up key in system_server, or leave it normal. */
  public String setVolumeUpDisabled(boolean disabled) throws Exception {
    return set(AudioSettings.VOLUP, disabled ? 1 : 0);
  }

  private String set(String key, int value) throws Exception {
    AudioSettings.check(key, value);
    root.run(
        Shell.guard()
            + Shell.lock("audio")
            + "K="
            + key
            + "\nV="
            + value
            + "\nold=$(getprop \"$K\")\n"
            + "setprop \"$K\" \"$V\"\n"
            + "[ \"$(getprop \"$K\")\" = \"$V\" ] || { setprop \"$K\" \"$old\"; fail 'The setting"
            + " did not save; nothing was changed.'; }\n"
            + "echo saved\n");
    return "Saved.";
  }
}
