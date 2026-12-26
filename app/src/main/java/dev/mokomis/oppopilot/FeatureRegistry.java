// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot;

import android.os.Build;
import dev.mokomis.oppopilot.audio.AudioFeature;
import dev.mokomis.oppopilot.controller.ControllerFeature;
import dev.mokomis.oppopilot.core.Feature;
import dev.mokomis.oppopilot.core.Firmware;
import dev.mokomis.oppopilot.display.DisplayFeature;
import dev.mokomis.oppopilot.gpu.GpuFeature;
import dev.mokomis.oppopilot.wifi.WifiFeature;
import java.util.*;

/** New features register here; no changes to navigation or the root executor are required. */
public final class FeatureRegistry {
  private FeatureRegistry() {}

  /** Full list of all registered features across all supported ROM variants. */
  public static List<Feature> registered() {
    return Collections.unmodifiableList(
        Arrays.asList(
            new OverviewFeature(),
            new dev.mokomis.oppopilot.updates.UpdatesFeature(),
            new AppsFeature(),
            new WifiFeature(),
            new GpuFeature(),
            new ControllerFeature(),
            new DisplayFeature(),
            new dev.mokomis.oppopilot.stylus.StylusFeature(),
            new AudioFeature(),
            new dev.mokomis.oppopilot.google.GoogleFeature(),
            new dev.mokomis.oppopilot.themestore.ThemeStoreFeature(),
            new dev.mokomis.oppopilot.tools.DeveloperFeature(),
            new RecoveryFeature()));
  }

  /** Features applicable to the given ROM variant ({@code null} returns all registered features). */
  public static List<Feature> allFor(Firmware.Variant variant) {
    if (variant == null) return registered();
    List<Feature> out = new ArrayList<>();
    for (Feature f : registered()) {
      if (f.supports(variant)) out.add(f);
    }
    return Collections.unmodifiableList(out);
  }

  /** Features active for the current tablet model ({@code Build.MODEL}). */
  public static List<Feature> all() {
    return allFor(Firmware.variant(Build.MODEL));
  }
}
