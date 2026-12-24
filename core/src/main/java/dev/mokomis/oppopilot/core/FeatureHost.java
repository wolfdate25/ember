// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.core;

import java.util.concurrent.Callable;
import java.util.function.Consumer;

public interface FeatureHost {
  RootExecutor root();

  <T> void task(String label, Callable<T> work, Consumer<T> done);

  /**
   * Runs a read-only background refresh without blocking navigation with the modal shield. Falls
   * back to {@link #task} for hosts that don't distinguish reads from writes.
   */
  default <T> void load(String label, Callable<T> work, Consumer<T> done) {
    task(label, work, done);
  }

  /** Confirms with a specific verb on the button, e.g. "Turn on" or "Uninstall". */
  void confirm(String title, String message, String action, Runnable run);

  default void confirm(String title, String message, Runnable action) {
    confirm(title, message, "Apply", action);
  }

  void openFeature(String id);

  void showApp(String packageName);

  void message(String message);

  /**
   * Notes that a saved change only applies after a KernelSU soft reboot. The host shows a small,
   * dismissible banner offering one and keeps collecting reasons, so several settings can be
   * changed before a single soft reboot. Never reboots by itself. Safe to call from any thread.
   */
  default void softRebootPending(String reason) {}

  /** Opens Android's document picker and copies the chosen file into Ember's private cache. */
  default void pickFile(Consumer<PickedFile> onPicked) {}
}
