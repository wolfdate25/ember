// SPDX-License-Identifier: GPL-3.0-only
// Adapted from zopulus/coogle VisibleCircleGestureHooks, NativeCircleStart and
// NativeCircleGestureListener (GPL-3.0, see THIRD_PARTY_NOTICES.md).
package dev.mokomis.oppopilot.google.hook;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.database.ContentObserver;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import dev.mokomis.oppopilot.google.GoogleSettings;
import java.lang.reflect.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * ColorOS 17 China visible gesture-bar Circle to Search bridge.
 *
 * <p>On China ColorOS 17 builds, {@code OplusCircleToSearchManagerExImpl} leaves
 * {@code registerObservers(Runnable)} empty and {@code OplusNavigationHandle.shouldHandlePress()}
 * returns false (often inlined into its inner GestureDetector listeners). Restoring the
 * independent {@code HomeHandleTouchEvent} listener on {@code GestureHomeHandleEventController},
 * deoptimizing the inlined callers, and waiting on the launcher's recents-animation callback lets
 * long-pressing the visible gesture bar launch Circle to Search cleanly even when launcher classes
 * are R8-obfuscated.
 */
final class VisibleCircleBridge {
  private VisibleCircleBridge() {}

  private static final long LOCK_SCREEN = 584L;
  private static final long NOTIFICATION_SHADE = 2052L;
  private static final String RECENTS_METADATA =
      "com.android.launcher.circle_to_search.recent_animation_finish";

  private static volatile boolean bound;
  private static volatile boolean domesticBridge;
  private static volatile Binding binding;
  private static volatile ListenerHandle listenerHandle;

  static boolean usesDomesticBridge() {
    return domesticBridge;
  }

  static boolean isRegistered() {
    ListenerHandle h = listenerHandle;
    return h != null && h.registered;
  }

  static boolean isGestureNavigation() {
    Binding b = binding;
    return b != null && b.isGestureNavigation();
  }

  static boolean permitsNow(Context context) {
    Binding b = binding;
    return b != null && b.permitsNow(context);
  }

  static void afterRecents(Context context, Runnable launch) {
    Binding b = binding;
    if (b == null) {
      if (HookEnv.on(GoogleSettings.CTS)) launch.run();
      return;
    }
    b.afterRecents(context, launch);
  }

  static boolean canStart(
      long flags, boolean splitMinimized, boolean foldRemapDisabled, boolean innerDisplay) {
    return (flags & (LOCK_SCREEN | NOTIFICATION_SHADE)) == 0
        && !splitMinimized
        && (!foldRemapDisabled || innerDisplay);
  }

  @android.annotation.SuppressLint({
    "BlockedPrivateApi",
    "PrivateApi",
    "SoonBlockedPrivateApi",
    "DiscouragedPrivateApi"
  })
  static synchronized void install(ClassLoader cl, Runnable onTrigger) {
    if (bound) return;
    try {
      Class<?> manager =
          HookEnv.optionalClass(
              cl,
              "com.oplus.systemui.navigationbar.gesture.otherbusiness.circlesearch.OplusCircleToSearchManagerExImpl");
      if (manager == null) {
        HookEnv.info("OplusCircleToSearchManagerExImpl not found; visible-bar bridge skipped");
        return;
      }
      boolean declaresRegister = false;
      for (Method m : manager.getDeclaredMethods()) {
        if (m.getName().equals("registerObservers")) {
          declaresRegister = true;
          break;
        }
      }
      domesticBridge = !declaresRegister;
      if (!domesticBridge) {
        HookEnv.info("EXP Circle to Search manager detected; visible-bar bridge not needed");
        bound = true;
        return;
      }

      Binding resolved = Binding.create(cl);
      binding = resolved;
      if (resolved != null) {
        new Handler(Looper.getMainLooper())
            .post(
                () -> {
                  if (!resolved.ensureSplitObserver())
                    HookEnv.info("split-screen observer unavailable at startup; will retry on gesture");
                });
      }

      Method register = manager.getMethod("registerObservers", Runnable.class);

      // CN's empty registerObservers can be inlined into NavBarHelper constructors.
      Class<?> navBarHelper =
          HookEnv.optionalClass(cl, "com.android.systemui.navigationbar.NavBarHelper");
      if (navBarHelper != null) {
        for (Constructor<?> ctor : navBarHelper.getDeclaredConstructors()) HookEnv.deoptimize(ctor);
      }

      Class<?> handle =
          cl.loadClass("com.oplus.systemui.navigationbar.gesture.sidegesture.OplusNavigationHandle");
      Field keyguard = HookEnv.field(handle, "isKeyguardShowing");
      Field inRange = HookEnv.field(handle, "inGestureXRange");
      if (keyguard == null || inRange == null) {
        HookEnv.info("OplusNavigationHandle fields missing; visible-bar bridge skipped");
        return;
      }

      Class<?> controllerClass =
          cl.loadClass(
              "com.oplus.systemui.navigationbar.gesture.otherbusiness.GestureHomeHandleEventController");
      Class<?> touchEvent = cl.loadClass(controllerClass.getName() + "$HomeHandleTouchEvent");
      Field instanceField = HookEnv.field(controllerClass, "INSTANCE");
      if (instanceField == null) return;
      Object controller = instanceField.get(null);

      // Native detector callbacks may inline shouldHandlePress from the boot oat file.
      deoptimizeCallers(
          cl,
          handle.getName() + "$1",
          new HashSet<>(Arrays.asList("onDown", "onShowPress", "onPreLongPress", "onLongPress", "onScroll")));
      deoptimizeCallers(
          cl, handle.getName() + "$2", new HashSet<>(Arrays.asList("onShowPress", "onLongPress")));

      Class<?> childrenClass =
          cl.loadClass("com.oplusos.systemui.common.observer.ChildrenModeObserver");
      Object children = childrenClass.getMethod("getInstance").invoke(null);
      Field childrenEnabled = HookEnv.field(childrenClass, "mIsChildrenMode");
      Uri childrenUri = resolveChildrenUri(childrenClass, children);

      Method shouldHandlePress = handle.getDeclaredMethod("shouldHandlePress");
      HookEnv.hook(
          shouldHandlePress,
          chain -> {
            if (HookEnv.on(GoogleSettings.CTS) && isRegistered()) {
              return !keyguard.getBoolean(chain.getThisObject())
                  && inRange.getBoolean(chain.getThisObject());
            }
            return chain.proceed();
          });

      HookEnv.hook(
          register,
          chain -> {
            Object result = chain.proceed();
            if (listenerHandle != null) return result;
            Context ctx = SystemUiHooks.appContext();
            if (ctx == null) return result;
            registerIndependentListener(
                ctx, controller, touchEvent, children, childrenEnabled, childrenUri, onTrigger);
            return result;
          });

      bound = true;
      HookEnv.info("ColorOS 17 visible gesture-bar Circle to Search bridge installed");
    } catch (Throwable t) {
      HookEnv.error("visible gesture-bar bridge install failed", t);
    }
  }

  private static void deoptimizeCallers(ClassLoader cl, String className, Set<String> names) {
    Class<?> cls = HookEnv.optionalClass(cl, className);
    if (cls == null) return;
    for (Method m : cls.getDeclaredMethods()) {
      if (names.contains(m.getName())) HookEnv.deoptimize(m);
    }
  }

  @SuppressWarnings("unchecked")
  private static Uri resolveChildrenUri(Class<?> childrenClass, Object children) {
    try {
      Object uriFn = childrenClass.getMethod("getUri").invoke(children);
      Object key = childrenClass.getMethod("getKey").invoke(children);
      if (uriFn instanceof Function && key instanceof String) {
        return ((Function<String, Uri>) uriFn).apply((String) key);
      }
    } catch (Throwable ignored) {
    }
    return null;
  }

  private static synchronized void registerIndependentListener(
      Context context,
      Object controller,
      Class<?> touchEvent,
      Object children,
      Field childrenEnabled,
      Uri childrenUri,
      Runnable onTrigger) {
    if (listenerHandle != null) return;
    try {
      Handler handler = new Handler(Looper.getMainLooper());
      BooleanSupplier allowed =
          () -> {
            if (!HookEnv.on(GoogleSettings.CTS)) return false;
            try {
              if (Settings.Secure.getInt(
                      context.getContentResolver(), "circle_to_search_enable_navi", 1)
                  != 1) return false;
            } catch (Throwable ignored) {
            }
            if (!isGestureNavigation()) return false;
            try {
              if (childrenEnabled != null && childrenEnabled.getBoolean(children)) return false;
            } catch (Throwable ignored) {
            }
            return true;
          };

      ListenerHandle handle =
          new ListenerHandle(
              controller,
              touchEvent,
              () -> {
                if (!allowed.getAsBoolean()) return;
                afterRecents(
                    context,
                    () -> {
                      if (allowed.getAsBoolean()) onTrigger.run();
                    });
              });

      Runnable refreshSafely =
          () -> {
            try {
              handle.update(allowed.getAsBoolean());
            } catch (Throwable t) {
              HookEnv.error("could not update visible circle gesture listener", t);
            }
          };

      ContentObserver observer =
          new ContentObserver(handler) {
            @Override
            public void onChange(boolean selfChange) {
              refreshSafely.run();
            }
          };
      try {
        context
            .getContentResolver()
            .registerContentObserver(
                Settings.Secure.getUriFor("circle_to_search_enable_navi"), false, observer);
        context
            .getContentResolver()
            .registerContentObserver(
                Settings.Secure.getUriFor("hide_navigationbar_enable"), false, observer);
        if (childrenUri != null) {
          context.getContentResolver().registerContentObserver(childrenUri, false, observer);
        }
        handle.update(allowed.getAsBoolean());
      } catch (Throwable t) {
        try {
          context.getContentResolver().unregisterContentObserver(observer);
        } catch (Throwable ignored) {
        }
        throw t;
      }

      listenerHandle = handle;
      handler.post(refreshSafely);
      HookEnv.info("registered independent visible circle gesture listener");
    } catch (Throwable t) {
      HookEnv.error("failed to register visible circle gesture listener", t);
    }
  }

  private interface BooleanSupplier {
    boolean getAsBoolean();
  }

  private static final class ListenerHandle {
    private final Object controller;
    private final Object proxy;
    private final Method add;
    private final Method remove;
    volatile boolean registered;

    ListenerHandle(Object controller, Class<?> listenerType, Runnable action) throws Exception {
      this.controller = controller;
      this.add = controller.getClass().getMethod("addHomeHandlerLongClickListener", listenerType);
      this.remove =
          controller.getClass().getMethod("removeHomeHandlerLongClickListener", listenerType);
      Method longPress = listenerType.getMethod("onLongPressed");
      if (!listenerType.isInterface() || longPress.getReturnType() != void.class) {
        throw new NoSuchMethodException("Unsupported HomeHandleTouchEvent interface");
      }
      this.proxy =
          Proxy.newProxyInstance(
              listenerType.getClassLoader(),
              new Class<?>[] {listenerType},
              (p, method, args) -> {
                if (method.getDeclaringClass() == Object.class) {
                  switch (method.getName()) {
                    case "equals":
                      return p == (args != null && args.length > 0 ? args[0] : null);
                    case "hashCode":
                      return System.identityHashCode(p);
                    case "toString":
                      return "Ember visible circle gesture listener";
                    default:
                      return null;
                  }
                }
                if (registered && method.equals(longPress)) action.run();
                return null;
              });
    }

    synchronized void update(boolean enabled) throws Exception {
      if (registered == enabled) return;
      (enabled ? add : remove).invoke(controller, proxy);
      registered = enabled;
    }
  }

  private static final class Binding {
    private final Method gestureNavigation;
    private final Class<?> proxyService;
    private final Field dependency;
    private final Method getDependency;
    private final Field state;
    private final Method getFlags;
    private final Method getProxy;
    private final Object childrenObserver;
    private final Field childrenMode;
    private final Method foldRemapDisabled;
    private final Object split;
    private final Method innerDisplay;
    private final Method registerSplit;
    private final Object splitObserver;
    private final Class<?> remoteListener;
    private final Constructor<?> remoteConstructor;
    private final Field remoteBinder;
    private final Method awaitRecents;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean splitMinimized;
    private boolean observingSplit;
    private Boolean needsRecentsCallback;

    private Binding(
        Method gestureNavigation,
        Class<?> proxyService,
        Field dependency,
        Method getDependency,
        Field state,
        Method getFlags,
        Method getProxy,
        Object childrenObserver,
        Field childrenMode,
        Method foldRemapDisabled,
        Object split,
        Method innerDisplay,
        Method registerSplit,
        Object splitObserver,
        Class<?> remoteListener,
        Constructor<?> remoteConstructor,
        Field remoteBinder,
        Method awaitRecents) {
      this.gestureNavigation = gestureNavigation;
      this.proxyService = proxyService;
      this.dependency = dependency;
      this.getDependency = getDependency;
      this.state = state;
      this.getFlags = getFlags;
      this.getProxy = getProxy;
      this.childrenObserver = childrenObserver;
      this.childrenMode = childrenMode;
      this.foldRemapDisabled = foldRemapDisabled;
      this.split = split;
      this.innerDisplay = innerDisplay;
      this.registerSplit = registerSplit;
      this.splitObserver = splitObserver;
      this.remoteListener = remoteListener;
      this.remoteConstructor = remoteConstructor;
      this.remoteBinder = remoteBinder;
      this.awaitRecents = awaitRecents;
    }

    @android.annotation.SuppressLint({
      "BlockedPrivateApi",
      "PrivateApi",
      "SoonBlockedPrivateApi",
      "DiscouragedPrivateApi"
    })
    static Binding create(ClassLoader cl) {
      try {
        Method gestureNav =
            cl.loadClass("com.oplus.systemui.navigationbar.utils.NavBarUtils")
                .getDeclaredMethod("isGestureSideMode");
        gestureNav.setAccessible(true);

        Class<?> proxyService = cl.loadClass("com.android.systemui.LauncherProxyService");
        Class<?> depClass = cl.loadClass("com.android.systemui.Dependency");
        Field depField = HookEnv.field(depClass, "sDependency");
        Method getDep = depClass.getDeclaredMethod("getDependencyInner", Object.class);
        getDep.setAccessible(true);
        Field stateField = HookEnv.field(proxyService, "mDefaultDisplaySysUIState");
        Method getFlags = stateField.getType().getDeclaredMethod("getFlags");
        getFlags.setAccessible(true);
        Method getProxy = proxyService.getDeclaredMethod("getProxy");
        getProxy.setAccessible(true);

        Class<?> childrenClass =
            cl.loadClass("com.oplusos.systemui.common.observer.ChildrenModeObserver");
        Object childrenObs = childrenClass.getMethod("getInstance").invoke(null);
        Field childrenField = HookEnv.field(childrenClass, "mIsChildrenMode");

        Method foldRemap =
            cl.loadClass("com.oplusos.systemui.common.feature.FeatureOption")
                .getDeclaredMethod("isFoldRemapDisabled");
        foldRemap.setAccessible(true);

        Class<?> splitClass = cl.loadClass("com.oplus.splitscreen.OplusSplitScreenManager");
        Object splitMgr = splitClass.getDeclaredMethod("getInstance").invoke(null);
        Method innerDisp = splitClass.getDeclaredMethod("isFolderInnerScreen");
        innerDisp.setAccessible(true);
        Class<?> obsIface = cl.loadClass("com.oplus.app.IOplusSplitScreenObserver");
        Method regSplit = splitClass.getDeclaredMethod("registerSplitScreenObserver", obsIface);
        regSplit.setAccessible(true);
        Class<?> obsType = cl.loadClass("com.oplus.app.OplusSplitScreenObserver");
        Object splitObs = obsType.getConstructor().newInstance();

        Class<?> remoteCb = Class.forName("android.os.RemoteCallback");
        Class<?> remoteL = Class.forName("android.os.RemoteCallback$OnResultListener");
        Constructor<?> remoteCtor = remoteCb.getConstructor(remoteL, Handler.class);
        Field remoteB = HookEnv.field(remoteCb, "mCallback");
        Method awaitRec =
            getProxy
                .getReturnType()
                .getDeclaredMethod("startCircleToSearchOnRecentsAnimRealFinish", remoteB.getType());
        awaitRec.setAccessible(true);

        Binding b =
            new Binding(
                gestureNav,
                proxyService,
                depField,
                getDep,
                stateField,
                getFlags,
                getProxy,
                childrenObs,
                childrenField,
                foldRemap,
                splitMgr,
                innerDisp,
                regSplit,
                splitObs,
                remoteL,
                remoteCtor,
                remoteB,
                awaitRec);

        Method onChanged = obsType.getDeclaredMethod("onStateChanged", String.class, Bundle.class);
        HookEnv.hook(
            onChanged,
            chain -> {
              Object r = chain.proceed();
              if (chain.getThisObject() == splitObs
                  && "splitScreenMinimizedChange".equals(chain.getArg(0))
                  && chain.getArg(1) instanceof Bundle) {
                b.splitMinimized = ((Bundle) chain.getArg(1)).getBoolean("isMinimized", false);
              }
              return r;
            });

        return b;
      } catch (Throwable t) {
        HookEnv.error("native circle start binding failed", t);
        return null;
      }
    }

    synchronized boolean ensureSplitObserver() {
      if (!observingSplit) {
        try {
          observingSplit = Boolean.TRUE.equals(registerSplit.invoke(split, splitObserver));
        } catch (Throwable ignored) {
          observingSplit = false;
        }
      }
      return observingSplit;
    }

    private Object launcherService() throws Exception {
      Object dep = dependency.get(null);
      return dep == null ? null : getDependency.invoke(dep, proxyService);
    }

    boolean isGestureNavigation() {
      try {
        return Boolean.TRUE.equals(gestureNavigation.invoke(null));
      } catch (Throwable t) {
        return false;
      }
    }

    boolean permitsNow(Context context) {
      try {
        ActivityManager am = context.getSystemService(ActivityManager.class);
        if (am == null) return false;
        if (!isGestureNavigation()
            || childrenMode.getBoolean(childrenObserver)
            || am.getLockTaskModeState() != ActivityManager.LOCK_TASK_MODE_NONE
            || !ensureSplitObserver()) {
          return false;
        }
        Object svc = launcherService();
        if (svc == null) return false;
        long flags = (Long) getFlags.invoke(state.get(svc));
        boolean foldRemap = Boolean.TRUE.equals(foldRemapDisabled.invoke(null));
        boolean inner = foldRemap && Boolean.TRUE.equals(innerDisplay.invoke(split));
        return canStart(flags, splitMinimized, foldRemap, inner);
      } catch (Throwable t) {
        HookEnv.error("permitsNow check failed", t);
        return false;
      }
    }

    void afterRecents(Context context, Runnable launch) {
      if (!HookEnv.on(GoogleSettings.CTS)) return;
      Runnable finish =
          () -> {
            if (HookEnv.on(GoogleSettings.CTS) && permitsNow(context)) launch.run();
          };
      try {
        if (needsRecentsCallback == null) {
          ApplicationInfo info =
              context
                  .getPackageManager()
                  .getApplicationInfo("com.android.launcher", PackageManager.GET_META_DATA);
          needsRecentsCallback =
              info.metaData != null && info.metaData.getBoolean(RECENTS_METADATA, false);
        }
        if (!needsRecentsCallback) {
          finish.run();
          return;
        }
        Object svc = launcherService();
        if (svc == null) {
          finish.run();
          return;
        }
        Object proxy = getProxy.invoke(svc);
        if (proxy == null) {
          finish.run();
          return;
        }
        AtomicBoolean pending = new AtomicBoolean(true);
        Object listener =
            Proxy.newProxyInstance(
                remoteListener.getClassLoader(),
                new Class<?>[] {remoteListener},
                (p, method, args) -> {
                  if (method.getDeclaringClass() == Object.class) {
                    switch (method.getName()) {
                      case "equals":
                        return p == (args != null && args.length > 0 ? args[0] : null);
                      case "hashCode":
                        return System.identityHashCode(p);
                      case "toString":
                        return "Ember recents circle callback";
                      default:
                        return null;
                    }
                  }
                  if (method.getName().equals("onResult") && pending.getAndSet(false)) finish.run();
                  return null;
                });
        Object callback = remoteConstructor.newInstance(listener, main);
        awaitRecents.invoke(proxy, remoteBinder.get(callback));
      } catch (Throwable t) {
        HookEnv.error("waiting for recents animation failed; falling back", t);
        finish.run();
      }
    }
  }
}
