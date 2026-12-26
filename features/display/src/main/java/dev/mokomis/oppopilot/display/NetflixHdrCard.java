// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.display;

import android.app.AlertDialog;
import android.content.Context;
import android.widget.LinearLayout;
import dev.mokomis.oppopilot.core.*;
import java.util.*;

/** Package-private UI card renderer for Netflix HDR10 / Dolby Vision & HEVC controls. */
final class NetflixHdrCard {
  private NetflixHdrCard() {}

  static void render(
      Context c,
      LinearLayout box,
      NetflixHdrRepository.Status st,
      NetflixHdrRepository repo,
      FeatureHost h,
      Runnable reload) {
    box.removeAllViews();
    Views.statusRow(
        box,
        "Active preset",
        st.enabled() ? Boolean.TRUE : null,
        NetflixHdrSettings.labelFor(st.presetId));
    Views.statusRow(
        box,
        "HEVC hardware codec",
        st.hevcEnabled ? Boolean.TRUE : null,
        st.hevcEnabled ? "Enabled (c2.qti.hevc.decoder.secure)" : "Off (Netflix default)");
    Views.statusRow(
        box,
        "Netflix app",
        st.netflixInstalled,
        st.netflixInstalled ? "Installed" : "Not installed");
    Views.statusRow(
        box,
        "Vector scope (Netflix)",
        st.inVectorScope == null ? null : st.vectorReady(),
        st.inVectorScope == null
            ? "Unknown"
            : st.vectorReady()
                ? "Ready"
                : !"enabled".equals(st.emberModule) ? "Ember off in Vector" : "Netflix not ticked");
    String drmLabel =
        st.cryptoProvider.isEmpty()
            ? "Not read yet (open Netflix once)"
            : st.cryptoProvider + (st.systemId.isEmpty() ? "" : " (ID " + st.systemId + ")");
    Views.statusRow(
        box,
        "Netflix Widevine",
        st.cryptoProvider.isEmpty() ? null : st.widevineL1(),
        drmLabel);
    Views.statusRow(
        box,
        "Server HDR flag",
        st.deviceConfig.isEmpty() ? null : st.hasHdrFlag(),
        st.deviceConfig.isEmpty()
            ? "Not read yet"
            : st.hasHdrFlag() ? "Present in deviceConfig" : "Absent in deviceConfig");
    if (!st.esnPrefix.isEmpty()) Views.caption(box, "Observed ESN: " + st.esnPrefix);
    if (!st.lastHookLine.isEmpty()) Views.caption(box, "Vector HDR log: " + st.lastHookLine);
    if (!st.lastHevcHookLine.isEmpty()) Views.caption(box, "Vector HEVC log: " + st.lastHevcHookLine);

    if (st.netflixInstalled && !st.vectorReady()) {
      Views.primaryButton(
          Views.actions(box),
          "Add Netflix to Vector scope",
          () ->
              h.task(
                  "Updating Vector scope",
                  repo::enableVectorScope,
                  msg -> {
                    h.message(msg);
                    reload.run();
                  }));
    }

    Views.heading(box, "HEVC hardware codec");
    Views.caption(
        box,
        "Lifts Netflix's server-side isHevcEnabled gate so OPPO Pad Mini's secure HEVC Main10"
            + " decoder appears in Supported Hardware Codecs and HEVC playback profiles. Works with"
            + " or without an HDR preset; no reboot or data clear needed.");
    LinearLayout hevcRow = Views.actions(box);
    boolean nextHevc = !st.hevcEnabled;
    Runnable toggleHevc =
        () ->
            h.task(
                nextHevc ? "Enabling Netflix HEVC" : "Disabling Netflix HEVC",
                () -> repo.setHevcEnabled(nextHevc),
                msg -> {
                  h.message(msg);
                  reload.run();
                });
    if (st.hevcEnabled) {
      Views.button(hevcRow, "Disable HEVC hardware codec", toggleHevc);
    } else {
      Views.primaryButton(hevcRow, "Enable HEVC hardware codec", toggleHevc);
    }

    Views.heading(box, "Device preset");
    Views.caption(
        box,
        "Applies only inside Netflix. No reboot needed—picking a preset stops Netflix so its next"
            + " launch uses the new identity.");

    List<String[]> choices = new ArrayList<>();
    choices.add(new String[] {NetflixHdrSettings.OFF, "Off (stock)"});
    for (NetflixHdrSettings.Profile p : NetflixHdrSettings.PROFILES)
      choices.add(new String[] {p.id, p.label});

    for (int i = 0; i < choices.size(); i += 2) {
      LinearLayout row = Views.actions(box);
      for (int j = i; j < Math.min(i + 2, choices.size()); j++) {
        String id = choices.get(j)[0];
        String label = choices.get(j)[1];
        boolean selected = id.equals(st.presetId);
        Runnable pick =
            () ->
                h.task(
                    "Saving Netflix HDR preset",
                    () -> repo.setPreset(id),
                    msg -> {
                      h.message(msg);
                      reload.run();
                    });
        if (selected) Views.primaryButton(row, "✓ " + label, pick);
        else Views.button(row, label, pick);
      }
    }

    NetflixHdrSettings.Profile active = NetflixHdrSettings.profileFor(st.presetId);
    if (active != null) {
      Views.caption(
          box,
          active.label
              + ": "
              + active.manufacturer
              + " / "
              + active.model
              + " ("
              + active.device
              + ") — "
              + active.note
              + ".");
    }

    if (st.netflixInstalled) {
      LinearLayout footer = Views.actions(box);
      Views.dangerButton(
          footer,
          "Clear Netflix data",
          () ->
              new AlertDialog.Builder(c)
                  .setTitle("Clear Netflix data?")
                  .setMessage(
                      "This signs you out of Netflix and clears downloads so Netflix generates a"
                          + " fresh ESN and downloads a new deviceConfig with the selected preset.")
                  .setPositiveButton(
                      "Clear data",
                      (d, w) ->
                          h.task(
                              "Clearing Netflix data",
                              repo::clearNetflixData,
                              msg -> {
                                h.message(msg);
                                reload.run();
                              }))
                  .setNegativeButton("Cancel", null)
                  .show());
    }
  }
}
