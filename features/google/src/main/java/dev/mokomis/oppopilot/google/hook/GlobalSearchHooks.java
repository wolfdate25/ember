// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.google.hook;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import dev.mokomis.oppopilot.google.GlobalSearchSettings;
import java.lang.reflect.Method;

/**
 * Intercepts ColorOS Launcher / SystemUI Global Search triggers ({@code com.heytap.quicksearchbox},
 * {@code GLOBAL_SEARCH}, {@code DOCK_SEARCH}, {@code gs://}) at the stable AOSP activity-launch
 * boundary ({@code Instrumentation.execStartActivity} and {@code ContextImpl.startActivity}) and
 * rewrites them to the configured replacement search app.
 */
final class GlobalSearchHooks {
  private GlobalSearchHooks() {}

  private static volatile boolean installed;
  private static volatile Method getProperty;

  static synchronized boolean install(ClassLoader cl) {
    if (installed) return false;
    int hooked = 0;

    // 1. android.app.Instrumentation.execStartActivity(...) — catches all Activity.startActivity*.
    try {
      Class<?> instr = Class.forName("android.app.Instrumentation");
      for (Method m : instr.getDeclaredMethods()) {
        if (!"execStartActivity".equals(m.getName())) continue;
        int intentIdx = findIntentParam(m);
        if (intentIdx < 0) continue;
        final int idx = intentIdx;
        HookEnv.hook(
            m,
            chain -> {
              Object raw = chain.getArg(idx);
              if (raw instanceof Intent) {
                Intent replaced = maybeRedirect((Intent) raw);
                if (replaced != null) {
                  Object[] copy = chain.getArgs().toArray();
                  copy[idx] = replaced;
                  return chain.proceed(copy);
                }
              }
              return chain.proceed();
            });
        hooked++;
      }
    } catch (Throwable t) {
      HookEnv.error("GlobalSearch Instrumentation hook failed", t);
    }

    // 2. android.app.ContextImpl.startActivity(...) — catches non-Activity context launches.
    try {
      Class<?> ctxImpl = Class.forName("android.app.ContextImpl");
      for (Method m : ctxImpl.getDeclaredMethods()) {
        if (!"startActivity".equals(m.getName())) continue;
        int intentIdx = findIntentParam(m);
        if (intentIdx < 0) continue;
        final int idx = intentIdx;
        HookEnv.hook(
            m,
            chain -> {
              Object raw = chain.getArg(idx);
              if (raw instanceof Intent) {
                Intent replaced = maybeRedirect((Intent) raw);
                if (replaced != null) {
                  Object[] copy = chain.getArgs().toArray();
                  copy[idx] = replaced;
                  return chain.proceed(copy);
                }
              }
              return chain.proceed();
            });
        hooked++;
      }
    } catch (Throwable t) {
      HookEnv.error("GlobalSearch ContextImpl hook failed", t);
    }

    if (hooked > 0) {
      installed = true;
      HookEnv.info("Global search hooks installed (" + hooked + ")");
      return true;
    }
    return false;
  }

  private static int findIntentParam(Method m) {
    Class<?>[] types = m.getParameterTypes();
    for (int i = 0; i < types.length; i++) {
      if (types[i] == Intent.class) return i;
    }
    return -1;
  }

  private static Intent maybeRedirect(Intent intent) {
    if (intent == null) return null;
    ComponentName cn = intent.getComponent();
    Uri data = intent.getData();
    boolean match =
        GlobalSearchSettings.isGlobalSearchIntent(
            intent.getAction(),
            intent.getPackage(),
            cn == null ? null : cn.getPackageName(),
            cn == null ? null : cn.getClassName(),
            data == null ? null : data.getScheme());
    if (!match) return null;

    String targetPkg = readTargetPkg();
    if (targetPkg.isEmpty()) return null;

    Intent out = buildTargetIntent(targetPkg);
    if (out == null) return null;
    HookEnv.info("Global search redirected -> " + targetPkg);
    return out;
  }

  private static String readTargetPkg() {
    try {
      Method m = getProperty;
      if (m == null) {
        m = Class.forName("android.os.SystemProperties").getMethod("get", String.class, String.class);
        getProperty = m;
      }
      Object raw = m.invoke(null, GlobalSearchSettings.PROP, "");
      return GlobalSearchSettings.normalize(raw == null ? "" : String.valueOf(raw));
    } catch (Throwable t) {
      return "";
    }
  }

  private static Intent buildTargetIntent(String targetPkg) {
    Context ctx = HookEnv.application();
    if (ctx == null) return null;
    try {
      android.content.pm.PackageManager pm = ctx.getPackageManager();
      if (pm == null) return null;
      if (GlobalSearchSettings.BUILTIN_PKG.equals(targetPkg)) {
        Intent i = new Intent(Intent.ACTION_MAIN);
        i.setComponent(
            new ComponentName(
                GlobalSearchSettings.BUILTIN_PKG, GlobalSearchSettings.BUILTIN_ACTIVITY));
        i.addFlags(
            Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_CLEAR_TOP
                | Intent.FLAG_ACTIVITY_NO_ANIMATION);
        if (pm.resolveActivity(i, 0) == null) {
          HookEnv.info("Global search target activity missing; falling back to stock: " + targetPkg);
          return null;
        }
        return i;
      }
      Intent launch = pm.getLaunchIntentForPackage(targetPkg);
      if (launch != null) {
        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        if (pm.resolveActivity(launch, 0) != null) return launch;
      }
      Intent fallback = new Intent(Intent.ACTION_MAIN);
      fallback.addCategory(Intent.CATEGORY_LAUNCHER);
      fallback.setPackage(targetPkg);
      fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
      if (pm.resolveActivity(fallback, 0) == null) {
        HookEnv.info("Global search target app unresolvable; falling back to stock: " + targetPkg);
        return null;
      }
      return fallback;
    } catch (Throwable t) {
      HookEnv.error("Global search target resolution failed for " + targetPkg, t);
      return null;
    }
  }
}
