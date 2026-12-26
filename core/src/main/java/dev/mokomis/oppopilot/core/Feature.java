// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.core;

import android.content.Context;
import android.view.View;

/** Feature modules own their screen and services; the app only registers and hosts them. */
public interface Feature {
  String id();

  String title();

  String description();

  /** Navigation icon (a tintable vector drawable), or 0 for a generic marker. */
  default int icon() {
    return 0;
  }

  /** Whether this feature applies to the given ROM variant (null = unknown model, defaults true). */
  default boolean supports(Firmware.Variant variant) {
    return true;
  }

  /** The problems this feature fixes, in the order its page presents them. */
  default java.util.List<Fix> fixes() {
    return java.util.Collections.emptyList();
  }

  /** What must be installed or enabled for this feature, checked on the setup checklist. */
  default java.util.List<Requirement> requirements() {
    return java.util.Collections.emptyList();
  }

  default java.util.List<DashboardControl> dashboard(Context context, FeatureHost host)
      throws Exception {
    return java.util.Collections.emptyList();
  }

  View createPage(Context context, FeatureHost host);
}
