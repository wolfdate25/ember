// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.core;

import android.annotation.SuppressLint;
import android.os.Build;
import android.util.Log;
import java.lang.reflect.Method;

/**
 * Shared runtime helpers for Ember's Xposed/Vector {@code ModuleEntry} classes: cached {@code
 * SystemProperties} access, unified {@link Firmware} device/ROM gate, {@code system_server}
 * ClassLoader check, and logcat fallback formatting. Keeps {@code :core} free of libxposed
 * dependencies.
 */
public final class HookSupport {
  private HookSupport() {}

  private static volatile Method getStringMethod;
  private static volatile Method getIntMethod;

  /** Reads a system property via reflection, returning {@code ""} on failure. */
  @SuppressLint("PrivateApi")
  public static String getProp(String key) {
    try {
      Method m = getStringMethod;
      if (m == null) {
        m =
            Class.forName("android.os.SystemProperties")
                .getMethod("get", String.class, String.class);
        getStringMethod = m;
      }
      Object v = m.invoke(null, key, "");
      return v == null ? "" : String.valueOf(v);
    } catch (Throwable ignored) {
      return "";
    }
  }

  /** Reads an integer system property via reflection, returning {@code fallback} on failure. */
  @SuppressLint("PrivateApi")
  public static int getIntProp(String key, int fallback) {
    try {
      Method m = getIntMethod;
      if (m == null) {
        m =
            Class.forName("android.os.SystemProperties")
                .getDeclaredMethod("getInt", String.class, int.class);
        m.setAccessible(true);
        getIntMethod = m;
      }
      Object v = m.invoke(null, key, fallback);
      return v instanceof Integer ? (Integer) v : fallback;
    } catch (Throwable ignored) {
      return fallback;
    }
  }

  /** Checks the unified {@link Firmware} device (CN or Global) and ColorOS/Android SDK gate. */
  public static boolean isSupportedDevice() {
    return Firmware.supportedModel(Build.MODEL)
        && Firmware.supported(Build.VERSION.SDK_INT, getProp("ro.build.version.oplusrom"));
  }

  /** Checks the unified {@link Firmware} gate restricted to one specific ROM variant. */
  public static boolean isSupportedDevice(Firmware.Variant required) {
    return required != null
        && Firmware.variant(Build.MODEL) == required
        && Firmware.supported(Build.VERSION.SDK_INT, getProp("ro.build.version.oplusrom"));
  }

  /** True when {@code cl} is the {@code system_server} services ClassLoader. */
  public static boolean isSystemServerLoader(ClassLoader cl) {
    if (cl == null) return false;
    try {
      cl.loadClass("com.android.server.SystemServer");
      return true;
    } catch (Throwable ignored) {
      return false;
    }
  }

  /** Logcat fallback when Vector's {@code XposedModule.log} rejects a call. */
  public static void logFallback(int priority, String tag, String message, Throwable t) {
    Log.println(priority, tag, t == null ? message : message + "\n" + Log.getStackTraceString(t));
  }
}
