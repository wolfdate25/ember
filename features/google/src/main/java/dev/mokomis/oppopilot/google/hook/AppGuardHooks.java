// SPDX-License-Identifier: GPL-3.0-only
// Adapted from ColorCTS GoogleAppGuardHooker (MIT, see THIRD_PARTY_LICENSE_COLORCTS.txt).
package dev.mokomis.oppopilot.google.hook;

import android.content.ComponentName;
import android.os.Binder;
import dev.mokomis.oppopilot.google.GoogleSettings;
import io.github.libxposed.api.XposedInterface;
import java.io.*;
import java.lang.reflect.Method;
import java.util.*;

/**
 * system_server: stop OPPO's app store (HeyTap Market) disabling or hiding Google's core apps, and
 * keep ColorOS 17's {@code pms_restore} ("special safe mode") from rolling Play Store back to its
 * launcherless system stub ({@code GooglePlayServicesUpdater}). Only those callers / safe-mode
 * rollbacks are blocked; the user and other apps are unaffected.
 */
final class AppGuardHooks {
  private AppGuardHooks() {}

  private static final int PER_USER_RANGE = 100000;
  private static final Set<String> PROTECTED =
      new HashSet<>(
          Arrays.asList(
              "com.android.vending",
              "com.google.android.gms",
              "com.google.android.gsf",
              "com.google.android.googlequicksearchbox",
              // Gemini: the Google app delegates the voice/assistant session to it. If the store
              // disables it, the power button and Hey Google break until a soft reboot.
              "com.google.android.apps.bard"));
  private static final Set<String> BLOCKED_CALLERS =
      new HashSet<>(Arrays.asList("com.heytap.market", "com.oppo.market"));
  /** COMPONENT_ENABLED_STATE_DISABLED, _DISABLED_USER, _DISABLED_UNTIL_USED. */
  private static final Set<Integer> DISABLE_STATES = new HashSet<>(Arrays.asList(2, 3, 4));

  private static volatile Map<Integer, String> appIdToPackage = new HashMap<>();

  static void install(ClassLoader cl) throws Exception {
    Class<?> c = cl.loadClass("com.android.server.pm.PackageManagerService$IPackageManagerImpl");
    int n = 0;
    for (Method m : c.getDeclaredMethods()) {
      XposedInterface.Hooker h;
      switch (m.getName()) {
        case "setApplicationEnabledSetting": // (pkg, state, flags, userId, callingPackage)
          if (m.getReturnType() != void.class || m.getParameterCount() < 2) continue;
          h = chain -> blocks(chain.getArg(0), chain.getArg(1), "disabling") ? null : chain.proceed();
          break;
        case "setComponentEnabledSetting": // (ComponentName, state, flags, userId, callingPackage)
          if (m.getReturnType() != void.class || m.getParameterCount() < 2) continue;
          h =
              chain -> {
                Object cn = chain.getArg(0);
                String pkg = cn instanceof ComponentName ? ((ComponentName) cn).getPackageName() : null;
                return blocks(pkg, chain.getArg(1), "disabling a component of") ? null : chain.proceed();
              };
          break;
        case "setComponentEnabledSettings": // (List<ComponentEnabledSetting>, userId, callingPackage)
          if (m.getReturnType() != void.class || m.getParameterCount() < 1) continue;
          h = AppGuardHooks::filterBatch;
          break;
        case "setApplicationHiddenSettingAsUser": // (pkg, hidden, userId): boolean
          if (!HookEnv.returnsBoolean(m) || m.getParameterCount() < 2) continue;
          h =
              chain ->
                  Boolean.TRUE.equals(chain.getArg(1)) && blocks(chain.getArg(0), 2, "hiding")
                      ? false
                      : chain.proceed();
          break;
        default:
          continue;
      }
      HookEnv.hook(m, h);
      n++;
    }
    n += installSpecialSafeModeGuard(cl);
    HookEnv.info("Google app guard hooks: " + n);
  }

  /**
   * ColorOS 17's {@code boot_monitor_service} sets {@code persist.sys.boot_monitor.mode=pms_restore}
   * after repeated system_server restarts, causing {@code PackageManagerServiceExtImpl} to skip
   * {@code /data/app} updates for packages in {@code OplusOsPackageManagerHelper.getSpecialSafeModePackageSet()}
   * (which includes {@code com.android.vending}). Excluding {@link #PROTECTED} packages prevents
   * Play Store from reverting to the launcherless {@code GooglePlayServicesUpdater} stub.
   */
  private static int installSpecialSafeModeGuard(ClassLoader cl) {
    try {
      Class<?> helper = cl.loadClass("com.android.server.pm.OplusOsPackageManagerHelper");
      Method m = helper.getDeclaredMethod("getSpecialSafeModePackageSet");
      HookEnv.hook(
          m,
          chain -> {
            Object res = chain.proceed();
            if (!HookEnv.on(GoogleSettings.GUARD) || !(res instanceof Set)) return res;
            Set<?> orig = (Set<?>) res;
            boolean hasProtected = false;
            for (String p : PROTECTED) {
              if (orig.contains(p)) {
                hasProtected = true;
                break;
              }
            }
            if (!hasProtected) return res;
            Set<Object> filtered = new LinkedHashSet<>();
            int removed = 0;
            for (Object entry : orig) {
              if (entry instanceof String && PROTECTED.contains(entry)) {
                removed++;
              } else {
                filtered.add(entry);
              }
            }
            HookEnv.info(
                "excluded " + removed + " protected Google package(s) from ColorOS special safe mode");
            return Collections.unmodifiableSet(filtered);
          });
      return 1;
    } catch (Throwable ignored) {
      return 0;
    }
  }

  private static boolean blocks(Object pkg, Object state, String what) {
    if (!HookEnv.on(GoogleSettings.GUARD)) return false;
    if (!PROTECTED.contains(pkg) || !DISABLE_STATES.contains(state)) return false;
    String caller = blockedCaller();
    if (caller == null) return false;
    HookEnv.info("blocked " + caller + " from " + what + " " + pkg);
    return true;
  }

  private static Object filterBatch(XposedInterface.Chain chain) throws Throwable {
    if (!HookEnv.on(GoogleSettings.GUARD) || !(chain.getArg(0) instanceof List))
      return chain.proceed();
    List<?> list = (List<?>) chain.getArg(0);
    String caller = blockedCaller();
    if (caller == null) return chain.proceed();
    List<Object> kept = new ArrayList<>();
    for (Object s : list) {
      boolean drop = false;
      try {
        String pkg = (String) s.getClass().getMethod("getPackageName").invoke(s);
        Object state = s.getClass().getMethod("getEnabledState").invoke(s);
        drop = PROTECTED.contains(pkg) && DISABLE_STATES.contains(state);
      } catch (Throwable ignored) {
      }
      if (!drop) kept.add(s);
    }
    if (kept.size() == list.size()) return chain.proceed();
    HookEnv.info("blocked " + caller + " from disabling " + (list.size() - kept.size()) + " Google entries");
    if (kept.isEmpty()) return null;
    Object[] args = chain.getArgs().toArray();
    args[0] = kept;
    return chain.proceed(args);
  }

  private static String blockedCaller() {
    String pkg = callerPackage();
    return pkg != null && BLOCKED_CALLERS.contains(pkg) ? pkg : null;
  }

  private static String callerPackage() {
    int appId = Binder.getCallingUid() % PER_USER_RANGE;
    String known = appIdToPackage.get(appId);
    if (known != null) return known;
    Map<Integer, String> map = new HashMap<>();
    try (BufferedReader r = new BufferedReader(new FileReader("/data/system/packages.list"))) {
      for (String line; (line = r.readLine()) != null; ) {
        String[] p = line.split(" ");
        if (p.length > 1 && p[1].matches("\\d+")) map.put(Integer.parseInt(p[1]) % PER_USER_RANGE, p[0]);
      }
      appIdToPackage = map;
    } catch (Throwable ignored) {
    }
    return appIdToPackage.get(appId);
  }
}
