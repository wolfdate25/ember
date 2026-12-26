// SPDX-License-Identifier: GPL-3.0-only
// Structure adapted from ColorCTS ModuleMain (MIT, see THIRD_PARTY_LICENSE_COLORCTS.txt).
package dev.mokomis.oppopilot.google.hook;

import dev.mokomis.oppopilot.core.Firmware;
import dev.mokomis.oppopilot.core.HookSupport;
import dev.mokomis.oppopilot.google.GoogleSettings;
import io.github.libxposed.api.XposedModule;

/**
 * Second Vector entry point in Ember's module (beside the refresh hook). A switch's hooks are only
 * installed when it was on as the process started, and every hook checks the switch again when it
 * runs: turning something off applies straight away, turning it on needs a soft reboot.
 */
public final class GoogleModuleEntry extends XposedModule {
  private boolean systemInstalled;

  @Override
  public void onModuleLoaded(ModuleLoadedParam param) {
    HookEnv.init(this);
    // Some Vector boot paths load modules after the system-server lifecycle event.
    if (param.isSystemServer()) installSystem(Thread.currentThread().getContextClassLoader());
  }

  @Override
  public void onSystemServerStarting(SystemServerStartingParam param) {
    installSystem(param.getClassLoader());
  }

  private synchronized void installSystem(ClassLoader cl) {
    if (systemInstalled
        || !HookSupport.isSupportedDevice(Firmware.Variant.CN)
        || !HookSupport.isSystemServerLoader(cl)) return;
    systemInstalled = true;
    if (HookEnv.on(GoogleSettings.CTS)) run("contextual search", () -> ContextualSearchHooks.install(cl));
    if (HookEnv.on(GoogleSettings.HOTWORD)) run("Hey Google", () -> AssistantHooks.installHotword(cl));
    if (HookEnv.on(GoogleSettings.POWER_KEY)) run("power button", () -> AssistantHooks.installPowerKey(cl));
    if (HookEnv.on(GoogleSettings.HOTWORD)
        || HookEnv.on(GoogleSettings.POWER_KEY)
        || HookEnv.on(GoogleSettings.CORNER_ASSIST))
      run("keep Google awake", () -> AssistantHooks.installKeepAwake(cl));
    if (HookEnv.on(GoogleSettings.GUARD)) run("app guard", () -> AppGuardHooks.install(cl));
    HookEnv.info("Google integrations ready in system");
  }

  @Override
  public void onPackageReady(PackageReadyParam param) {
    if (!param.isFirstPackage() || !HookSupport.isSupportedDevice(Firmware.Variant.CN)) return;
    boolean cts = HookEnv.on(GoogleSettings.CTS);
    boolean corner = HookEnv.on(GoogleSettings.CORNER_ASSIST);
    boolean power = HookEnv.on(GoogleSettings.POWER_KEY);
    ClassLoader cl = param.getClassLoader();
    switch (param.getPackageName()) {
      case "com.android.systemui":
        run("Global search (SystemUI)", () -> GlobalSearchHooks.install(cl));
        if (cts || corner || power)
          run(
              "SystemUI",
              () -> {
                if (SystemUiHooks.install(cl)) HookEnv.info("Google integrations ready in systemui");
              });
        break;
      case "com.android.launcher":
        run("Global search (launcher)", () -> GlobalSearchHooks.install(cl));
        if (cts || corner)
          run(
              "launcher",
              () -> {
                if (LauncherHooks.install(cl)) HookEnv.info("Google integrations ready in launcher");
              });
        break;
      case ContextualSearchHooks.GSA:
        if (cts) {
          run("Google app", () -> GoogleAppSpoof.install(cl));
          HookEnv.info("Google integrations ready in google");
        }
        break;
      default:
    }
  }

  private interface Step {
    void run() throws Exception;
  }

  private static void run(String label, Step step) {
    try {
      step.run();
    } catch (Throwable t) {
      HookEnv.error(label + " hooks failed", t);
    }
  }
}
