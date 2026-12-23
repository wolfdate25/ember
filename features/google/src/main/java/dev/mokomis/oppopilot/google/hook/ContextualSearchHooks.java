// SPDX-License-Identifier: GPL-3.0-only
// Adapted from ColorCTS CSMSHooker (MIT, see THIRD_PARTY_LICENSE_COLORCTS.txt).
package dev.mokomis.oppopilot.google.hook;

import android.content.Context;
import android.os.Binder;
import android.os.Process;
import dev.mokomis.oppopilot.google.GoogleSettings;
import java.lang.reflect.Method;
import java.util.*;

/**
 * system_server: start Android's contextual search service on China firmware, point it at the
 * Google app, and let SystemUI and the launcher (only) past its permission checks.
 */
final class ContextualSearchHooks {
  private ContextualSearchHooks() {}

  static final String GSA = "com.google.android.googlequicksearchbox";
  private static final Set<String> TRUSTED =
      new HashSet<>(Arrays.asList("com.android.systemui", "com.android.launcher", "com.oplus.launcher"));
  private static final Map<Integer, Boolean> trustedUids = new HashMap<>();
  private static int configId;

  static void install(ClassLoader cl) throws Exception {
    HookEnv.hookContextualSearchFeature(
        cl,
        "com.android.server.pm.PackageManagerService",
        "com.android.server.pm.PackageManagerService$IPackageManagerImpl",
        "com.android.server.pm.ComputerEngine",
        "android.app.ApplicationPackageManager");

    configId =
        cl.loadClass("com.android.internal.R$string")
            .getField("config_defaultContextualSearchPackageName")
            .getInt(null);

    // The service only starts when the OEM config names a package; China builds leave it empty.
    List<Method> gates = HookEnv.methods(cl.loadClass("com.android.server.SystemServer"), "deviceHasConfigString");
    if (gates.isEmpty()) HookEnv.info("deviceHasConfigString not found; the service may not start");
    for (Method m : gates) {
      if (!HookEnv.returnsBoolean(m)) continue;
      HookEnv.hook(
          m,
          chain -> {
            if (HookEnv.on(GoogleSettings.CTS) && chain.getArgs().contains(configId)) return true;
            return chain.proceed();
          });
    }

    Class<?> csms = cl.loadClass("com.android.server.contextualsearch.ContextualSearchManagerService");
    List<Class<?>> targets = new ArrayList<>();
    targets.add(csms);
    targets.addAll(Arrays.asList(csms.getDeclaredClasses()));

    for (Class<?> target : targets) {
      for (Method m : target.getDeclaredMethods()) {
        String name = m.getName();
        if (name.equals("getContextualSearchPackageName") && m.getReturnType() == String.class) {
          HookEnv.hook(m, chain -> HookEnv.on(GoogleSettings.CTS) ? GSA : chain.proceed());
        } else if ((name.equals("enforcePermission") || name.equals("enforceForegroundApp"))
            && m.getReturnType() == void.class) {
          HookEnv.hook(
              m,
              chain ->
                  HookEnv.on(GoogleSettings.CTS) && trustedCaller() ? null : chain.proceed());
        } else if (name.equals("startContextualSearch")) {
          HookEnv.hook(
              m,
              chain -> {
                if (!HookEnv.on(GoogleSettings.CTS) || !trustedCaller()) return chain.proceed();
                HookEnv.info("contextual search requested by uid " + Binder.getCallingUid());
                long token = Binder.clearCallingIdentity();
                try {
                  return chain.proceed();
                } finally {
                  Binder.restoreCallingIdentity(token);
                }
              });
        }
      }
    }
  }

  private static boolean trustedCaller() {
    int uid = Binder.getCallingUid();
    if (uid == Process.SYSTEM_UID || uid == Process.myUid()) return true;
    synchronized (trustedUids) {
      Boolean known = trustedUids.get(uid);
      if (known != null) return known;
    }
    boolean trusted = false;
    try {
      Context c = HookEnv.systemContext();
      String[] pkgs = c == null ? null : c.getPackageManager().getPackagesForUid(uid);
      if (pkgs != null) for (String p : pkgs) trusted |= TRUSTED.contains(p);
    } catch (Throwable ignored) {
    }
    synchronized (trustedUids) {
      trustedUids.put(uid, trusted);
    }
    return trusted;
  }
}
