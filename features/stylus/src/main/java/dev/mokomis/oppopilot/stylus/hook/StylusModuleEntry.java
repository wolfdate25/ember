// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.stylus.hook;

import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.view.InputEvent;
import android.view.MotionEvent;
import dev.mokomis.oppopilot.core.Firmware;
import dev.mokomis.oppopilot.stylus.StylusSettings;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.ArrayList;

/**
 * {@code system_server} stylus hooks, loaded by Vector as part of Ember's module (scope: System
 * Framework only — third-party note app processes are never injected, avoiding anti-tamper crashes
 * such as Play Integrity PairIP).
 *
 * <ul>
 *   <li><b>VRR VSync phase offset:</b> hooks {@code OPlusVSyncModulator.setFrontPackageName} and,
 *       when the foreground app is in Ember's stylus whitelist ({@code
 *       persist.ember.stylus.p.<hash>=1}), requests the same VSync phase offset ({@code 1, -2.0f,
 *       +2.0f}) that ColorOS stock Notes requests via {@code LatencyReduceUtils}.
 *   <li><b>Stylus UAH scheduler boost (optional):</b> hooks {@code
 *       PointerEventDispatcher.onInputEvent} and, when {@code persist.ember.stylus.uah=1} and a
 *       whitelisted app is in the foreground, acquires {@code UAH_EVENT_STYLUS_OPERATE (157)} on
 *       stylus {@code ACTION_DOWN} and releases it on {@code ACTION_UP}, {@code ACTION_CANCEL}, or
 *       foreground app exit.
 * </ul>
 */
public final class StylusModuleEntry extends XposedModule {
  private static final String TAG = "EmberStylus";
  private static final String VSYNC_MODULATOR_CLASS = "com.oplus.vrr.OPlusVSyncModulator";
  private static final String POINTER_DISPATCHER_CLASS =
      "com.android.server.wm.PointerEventDispatcher";

  private boolean installed;
  private Method getProperty;
  private Method getIntProperty;
  private Method setVsyncConfig;

  private volatile String activeWhitelistedPkg;
  private volatile boolean uahBoostRequested;

  private final Object uahInitLock = new Object();
  private volatile Handler uahHandler;
  private Object uahClient;
  private Method uahAcquireEvent;
  private Method uahRelease;
  private Constructor<?> uahEventRequestCtor;
  private boolean uahInitFailed;
  private int activeUahHandle = -1;

  @Override
  public void onModuleLoaded(ModuleLoadedParam param) {
    if (param.isSystemServer()) install(Thread.currentThread().getContextClassLoader());
  }

  @Override
  public void onSystemServerStarting(SystemServerStartingParam param) {
    install(param.getClassLoader());
  }

  private synchronized void install(ClassLoader cl) {
    if (installed || cl == null || !supported()) return;
    try {
      cl.loadClass("com.android.server.SystemServer");
    } catch (Throwable notServicesLoader) {
      return;
    }
    installed = true;
    installVsyncModulatorHook(cl);
    installPointerBoostHook(cl);
    note(Log.INFO, "Ember stylus hooks ready in system", null);
  }

  // ---- 1. VRR VSync phase offset on foreground app switch ----

  private void installVsyncModulatorHook(ClassLoader cl) {
    try {
      Class<?> modulator = cl.loadClass(VSYNC_MODULATOR_CLASS);
      Method setFront = modulator.getDeclaredMethod("setFrontPackageName", String.class);
      setFront.setAccessible(true);
      Method setConfig =
          modulator.getDeclaredMethod(
              "setVsyncConfig", int.class, float.class, float.class, String.class);
      setConfig.setAccessible(true);
      setVsyncConfig = setConfig;

      hook(setFront)
          .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
          .intercept(
              chain -> {
                Object result = chain.proceed();
                Object arg0 = chain.getArg(0);
                String pkg = arg0 instanceof String ? (String) arg0 : null;
                onForegroundPackageChanged(chain.getThisObject(), pkg);
                return result;
              });
      note(Log.INFO, "VRR VSync modulator hook installed", null);
    } catch (Throwable t) {
      note(Log.ERROR, "VRR VSync modulator hook failed", t);
    }
  }

  private void onForegroundPackageChanged(Object modulator, String pkg) {
    String prev = activeWhitelistedPkg;
    if (prev != null && !prev.equals(pkg)) {
      postReleaseUahBoost();
    }
    if (pkg == null || pkg.isEmpty() || !isWhitelisted(pkg)) {
      activeWhitelistedPkg = null;
      return;
    }
    activeWhitelistedPkg = pkg;
    Method m = setVsyncConfig;
    if (m != null && modulator != null) {
      try {
        m.invoke(
            modulator,
            1,
            StylusSettings.VSYNC_APP_OFFSET,
            StylusSettings.VSYNC_SF_OFFSET,
            pkg);
      } catch (Throwable t) {
        note(Log.WARN, "setVsyncConfig failed for " + pkg, t);
      }
    }
  }

  // ---- 2. Optional UAH_EVENT_STYLUS_OPERATE (157) scheduler boost ----

  private void installPointerBoostHook(ClassLoader cl) {
    try {
      Class<?> dispatcher = cl.loadClass(POINTER_DISPATCHER_CLASS);
      Method onInputEvent = dispatcher.getDeclaredMethod("onInputEvent", InputEvent.class);
      onInputEvent.setAccessible(true);
      hook(onInputEvent)
          .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
          .intercept(
              chain -> {
                String pkg = activeWhitelistedPkg;
                if (pkg != null) {
                  Object arg0 = chain.getArg(0);
                  if (arg0 instanceof MotionEvent) {
                    handleStylusMotion(pkg, (MotionEvent) arg0);
                  }
                }
                return chain.proceed();
              });
      note(Log.INFO, "Stylus pointer UAH hook installed", null);
    } catch (Throwable t) {
      note(Log.ERROR, "Stylus pointer UAH hook failed", t);
    }
  }

  /**
   * Runs on {@code system_server}'s {@code android.ui} input thread: never perform blocking Binder
   * IPC or shared-lock waits inline here; offload all UAH work to {@link #uahWorker()}.
   */
  private void handleStylusMotion(String pkg, MotionEvent ev) {
    int action = ev.getActionMasked();
    if (action == MotionEvent.ACTION_DOWN) {
      if (ev.getPointerCount() <= 0) return;
      int tool = ev.getToolType(0);
      if (tool != MotionEvent.TOOL_TYPE_STYLUS && tool != MotionEvent.TOOL_TYPE_ERASER) return;
      uahBoostRequested = true;
      Handler h = uahWorker();
      if (h != null) h.post(() -> acquireUahBoostOnWorker(pkg));
    } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
      if (uahBoostRequested) {
        postReleaseUahBoost();
      }
    }
  }

  private Handler uahWorker() {
    Handler h = uahHandler;
    if (h != null) return h;
    synchronized (uahInitLock) {
      if (uahHandler != null) return uahHandler;
      try {
        HandlerThread t = new HandlerThread("EmberStylus-uah");
        t.start();
        uahHandler = new Handler(t.getLooper());
        return uahHandler;
      } catch (Throwable t) {
        note(Log.WARN, "Failed to start EmberStylus UAH worker thread", t);
        return null;
      }
    }
  }

  private void postReleaseUahBoost() {
    uahBoostRequested = false;
    Handler h = uahHandler;
    if (h != null) {
      h.removeCallbacksAndMessages(null);
      h.post(this::releaseUahBoostOnWorker);
    }
  }

  private void acquireUahBoostOnWorker(String pkg) {
    if (!uahBoostRequested || !pkg.equals(activeWhitelistedPkg)) {
      releaseUahBoostOnWorker();
      return;
    }
    if (!isWhitelisted(pkg)
        || !StylusSettings.isUahBoostEnabled(getProp(StylusSettings.UAH_BOOST))) {
      releaseUahBoostOnWorker();
      return;
    }
    if (!ensureUahClient()) return;
    if (activeUahHandle > 0) {
      try {
        uahRelease.invoke(uahClient, activeUahHandle);
      } catch (Throwable ignored) {
      }
      activeUahHandle = -1;
    }
    try {
      Object req =
          uahEventRequestCtor.newInstance(
              StylusSettings.UAH_EVENT_STYLUS_OPERATE,
              pkg,
              StylusSettings.UAH_TIMEOUT_MS,
              null);
      Object res = uahAcquireEvent.invoke(uahClient, req);
      if (res instanceof Integer && (Integer) res > 0) {
        activeUahHandle = (Integer) res;
      }
    } catch (Throwable t) {
      note(Log.WARN, "UAH acquireEvent(157) failed", t);
    }
  }

  private void releaseUahBoostOnWorker() {
    if (activeUahHandle <= 0 || uahClient == null || uahRelease == null) {
      activeUahHandle = -1;
      return;
    }
    try {
      uahRelease.invoke(uahClient, activeUahHandle);
    } catch (Throwable ignored) {
    }
    activeUahHandle = -1;
  }

  private boolean ensureUahClient() {
    if (uahClient != null) return true;
    if (uahInitFailed) return false;
    try {
      Class<?> clientClass = Class.forName("com.oplus.uah.UAHResClient");
      Class<?> reqClass = Class.forName("com.oplus.uah.info.UAHEventRequest");
      Method get = clientClass.getMethod("get", Class.class);
      Object client = get.invoke(null, StylusModuleEntry.class);
      if (client == null) {
        uahInitFailed = true;
        return false;
      }
      uahEventRequestCtor =
          reqClass.getConstructor(int.class, String.class, int.class, ArrayList.class);
      uahAcquireEvent = clientClass.getMethod("acquireEvent", reqClass);
      uahRelease = clientClass.getMethod("release", int.class);
      uahClient = client;
      return true;
    } catch (Throwable t) {
      uahInitFailed = true;
      note(Log.WARN, "UAHResClient unavailable in system_server", t);
      return false;
    }
  }

  // ---- Helpers ----

  private boolean isWhitelisted(String pkg) {
    try {
      Method m = getIntProperty;
      if (m == null) {
        m =
            Class.forName("android.os.SystemProperties")
                .getDeclaredMethod("getInt", String.class, int.class);
        m.setAccessible(true);
        getIntProperty = m;
      }
      return (Integer) m.invoke(null, StylusSettings.packagePropertyFor(pkg), 0) == 1;
    } catch (Throwable ignored) {
      return false;
    }
  }

  private String getProp(String key) {
    try {
      Method m = getProperty;
      if (m == null) {
        m =
            Class.forName("android.os.SystemProperties")
                .getMethod("get", String.class, String.class);
        getProperty = m;
      }
      Object v = m.invoke(null, key, "");
      return v == null ? "" : String.valueOf(v);
    } catch (Throwable ignored) {
      return "";
    }
  }

  private void note(int priority, String message, Throwable t) {
    try {
      if (t == null) log(priority, null, message);
      else log(priority, null, message, t);
    } catch (Throwable e) {
      Log.println(
          priority, TAG, t == null ? message : message + "\n" + Log.getStackTraceString(t));
    }
  }

  private static boolean supported() {
    String rom = "";
    try {
      rom =
          String.valueOf(
              Class.forName("android.os.SystemProperties")
                  .getMethod("get", String.class)
                  .invoke(null, "ro.build.version.oplusrom"));
    } catch (Throwable ignored) {
    }
    return Firmware.MODEL.equals(android.os.Build.MODEL)
        && Firmware.supported(android.os.Build.VERSION.SDK_INT, rom);
  }
}
