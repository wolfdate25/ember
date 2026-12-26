// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.audio;

import android.content.Context;
import android.view.View;
import android.widget.*;
import dev.mokomis.oppopilot.core.*;
import java.util.*;

public final class AudioFeature implements Feature {
  public static final Fix LOW_LATENCY =
      new Fix(
          "audio.lowlatency",
          "Low-latency audio",
          "ColorOS only lets apps on its allowlists use Android's fast audio paths; everything"
              + " else gets extra delay.",
          "Android has two fast ways to play sound: the raw path (a fast mixer with small"
              + " buffers) and MMAP (the app writes almost directly to the audio hardware). On this"
              + " tablet the ColorOS audio policy only grants them to apps on two vendor"
              + " allowlists. Every other app goes through the normal buffered path, which adds"
              + " delay that you notice in game streaming and music apps.",
          "For each app you switch on, Ember adds it to both allowlists in an override of the"
              + " vendor policy. Every other entry is kept, including existing Punktfunk entries,"
              + " and the original file from before any audio manager is preserved so it can be"
              + " restored exactly.",
          "This makes an app eligible; the app still has to ask for a fast path itself. Saving"
              + " interrupts sound for a moment while audio restarts. Raw changes apply right"
              + " away; MMAP changes need a reboot.");

  public static final Fix LHDC =
      new Fix(
          "audio.lhdc",
          "LHDC for your Bluetooth headphones",
          "ColorOS only offers the LHDC codec to headphones on its own list, so others fall back to"
              + " a lower-quality codec.",
          "ColorOS's Bluetooth stack enables LHDC v3 only for devices whose address appears in the"
              + " [OplusA2dpEnableLhdcV3Codec] section of its interop list. Headphones that"
              + " support LHDC but aren't listed connect with AAC or SBC instead.",
          "Ember rebuilds the interop list from the stock file with the address prefixes you choose"
              + " (the first three bytes, which identify the maker), and mounts it over the stock"
              + " file. Nothing on the system partition is modified. It's applied when you save,"
              + " and again at startup by a small helper.",
          "A prefix covers every device from that maker that uses it. The headphones must support"
              + " LHDC themselves. Turn Bluetooth off and on after saving; check the codec in"
              + " Developer options while connected. Audio quality hasn't been measured.");

  public String id() {
    return "audio";
  }

  public String title() {
    return "Audio";
  }

  public String description() {
    return "Low-latency audio paths, finer media volume, Volume-Up key suppressor, and LHDC for"
        + " Bluetooth headphones.";
  }

  public int icon() {
    return R.drawable.op_ic_feature_audio;
  }

  public static final Fix GRANULAR =
      new Fix(
          "audio.granular",
          "Finer media volume",
          "ColorOS's media volume jumps in big steps, so the volume keys can't land on the level"
              + " you want.",
          "ColorOS runs media volume on a fine 0–160 internal range but forces each Volume key"
              + " press to move a tenth of it, so about sixteen presses cover the whole range and"
              + " the quiet end is coarse.",
          "Ember's system_server hook rescales just that forced media-key step so the whole range"
              + " is covered in about a hundred presses instead. Nothing else about volume"
              + " changes, and turning it off restores ColorOS's stock stepping.",
          "Requires Zygisk Next and Vector, with Ember enabled for System Framework, and one soft"
              + " reboot to load. Changes only the Volume key step for media; the slider and"
              + " maximum loudness are unchanged. Once loaded, toggles apply right away.");

  public static final Fix VOLUP =
      new Fix(
          "audio.volup",
          "Disable the Volume-Up key",
          "The Pad Mini's Volume-Up key sits where a telescopic controller grips it, so the"
              + " controller keeps pressing it and the volume creeps up on its own.",
          "The volume rocker is placed so a clamping controller rests on the Volume-Up half,"
              + " repeating the key and raising the volume while you play.",
          "Ember's system_server hook drops the Volume-Up key before anything acts on it, so the"
              + " key does nothing until you turn this off. Volume-Down and the on-screen slider"
              + " still work. A quick-settings tile toggles the same setting.",
          "Requires Zygisk Next and Vector, with Ember enabled for System Framework, and one soft"
              + " reboot to load. Disables the physical Volume-Up key everywhere while on; once"
              + " loaded, toggles apply right away.");

  public List<Fix> fixes() {
    return Arrays.asList(LOW_LATENCY, LHDC, GRANULAR, VOLUP);
  }

  public List<DashboardControl> dashboard(Context c, FeatureHost h) throws Exception {
    VolumeRepository volume = new VolumeRepository(h.root());
    VolumeRepository.State v = volume.read();
    LhdcRepository.State lhdc = new LhdcRepository(new AndroidAssets(c), h.root()).read();
    boolean lhdcActive = lhdc.active();
    String lhdcDetail =
        lhdc.prefixes.isEmpty()
            ? "No Bluetooth prefixes added"
            : lhdc.prefixes.size() + " prefix(es) saved";
    String lhdcStatus =
        lhdcActive
            ? (lhdc.codec.isEmpty() ? "Bind mount active" : "Active · codec " + lhdc.codec)
            : lhdc.prefixes.isEmpty() ? "Off" : "Saved, not mounted";
    return Arrays.asList(
        DashboardControl.link(
                "Low-latency audio", "Switched on per app; there's no global override.", "apps")
            .fixes(LOW_LATENCY),
        new DashboardControl(
                "LHDC allowlist", lhdcDetail, lhdcStatus, lhdcActive, "audio", "", "", null)
            .fixes(LHDC),
        new DashboardControl(
                "Finer media volume",
                "The Volume keys move media volume in about 100 fine steps",
                !v.granular()
                    ? "OFF"
                    : v.hooksReady
                        ? "ON"
                        : !v.hooksKnown ? "Saved · needs Zygisk Next + Vector" : "Saved · needs soft reboot",
                v.granular(),
                "audio",
                "The Volume keys will move media volume in about 100 fine steps. Requires Zygisk"
                    + " Next and Vector (Ember enabled for System Framework).",
                "ColorOS's stock volume stepping returns.",
                volume::setGranular)
            .fixes(GRANULAR),
        new DashboardControl(
                "Disable Volume-Up key",
                "Drops the Volume-Up key so a controller can't keep pressing it",
                !v.volumeUpDisabled()
                    ? "OFF"
                    : v.hooksReady
                        ? "ON"
                        : !v.hooksKnown ? "Saved · needs Zygisk Next + Vector" : "Saved · needs soft reboot",
                v.volumeUpDisabled(),
                "audio",
                "The physical Volume-Up key stops responding; Volume-Down and the on-screen slider"
                    + " still work. Requires Zygisk Next and Vector (Ember enabled for System"
                    + " Framework).",
                "The Volume-Up key works normally again.",
                volume::setVolumeUpDisabled)
            .fixes(VOLUP));
  }

  public View createPage(Context c, FeatureHost h) {
    LinearLayout l = Views.page(c);
    AudioRepository repo = new AudioRepository(h.root());
    LinearLayout state = new LinearLayout(c);
    state.setOrientation(LinearLayout.VERTICAL);
    Runnable read =
        () ->
            h.load(
                "Reading audio policy",
                () -> {
                  repo.load();
                  return repo.description();
                },
                d -> {
                  state.removeAllViews();
                  boolean stock = d.startsWith("Stock");
                  Views.statusRow(
                      state, "Policy in use", null, stock ? "Stock" : "Ember override");
                  Views.caption(state, d + ".");
                });
    Views.header(l, title(), description(), read);
    LinearLayout card = Views.fixCard(l, LOW_LATENCY);
    card.addView(state);
    Views.primaryButton(Views.actions(card), "Choose apps", () -> h.openFeature("apps"));

    VolumeSection.add(l, c, h);

    LinearLayout undo = Views.card(l);
    Views.title(undo, "Undo low-latency audio changes");
    Views.heading(undo, "Restore the original file");
    Views.body(
        undo,
        "Puts back the override exactly as it was before any audio manager changed it, removing"
            + " every per-app change. Refused if something else has edited the file since.");
    Views.dangerButton(
        Views.actions(undo),
        "Restore original…",
        () ->
            h.confirm(
                "Restore the original audio file?",
                "All per-app low-latency choices are undone. Sound stops for a moment while audio"
                    + " restarts; MMAP changes take effect after a reboot.",
                "Restore",
                () ->
                    h.task(
                        "Restoring original audio file",
                        () -> {
                          repo.load();
                          repo.restoreOriginal();
                          return "";
                        },
                        r -> {
                          h.message("Original restored. MMAP changes take effect after reboot.");
                          read.run();
                        })));
    Views.divider(undo);
    Views.heading(undo, "Return to stock audio");
    Views.body(
        undo,
        "Removes the override completely, but only if none existed before the first audio"
            + " manager. Your earlier Punktfunk override is protected and is never deleted.");
    Views.dangerButton(
        Views.actions(undo),
        "Return to stock…",
        () ->
            h.confirm(
                "Return to stock audio?",
                "The vendor policy is used again. Sound stops for a moment while audio restarts.",
                "Return to stock",
                () ->
                    h.task(
                        "Returning to stock audio",
                        () -> {
                          repo.load();
                          repo.restoreStock();
                          return "";
                        },
                        r -> {
                          h.message("Stock restored. MMAP changes take effect after reboot.");
                          read.run();
                        })));

    // LHDC last: its paired-device list can get long, so keep it below the other controls.
    LhdcSection.add(l, c, h);
    read.run();
    return Views.scroll(l);
  }
}
