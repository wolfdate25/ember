// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.themestore.hook;

import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInstaller;
import android.util.Log;
import dev.mokomis.oppopilot.core.Firmware;
import dev.mokomis.oppopilot.themestore.ThemeAnchors;
import dev.mokomis.oppopilot.themestore.ThemeDex;
import dev.mokomis.oppopilot.themestore.ThemeStoreSettings;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.io.File;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;

/**
 * Vector entry point for {@code com.heytap.themestore} and the {@code system_server} install guard
 * for {@link ThemeStoreSettings#NO_UPDATE}.
 *
 * <p>Inside {@code com.heytap.themestore}, only switches enabled at process start are scanned and
 * hooked; every hook re-reads its {@code persist.ember.themestore.*} property live on invocation so
 * turning a switch off applies immediately. Inside {@code system_server}, the two lightweight
 * {@code PackageInstaller} hooks are installed once and gated live by {@code
 * persist.ember.themestore.noupdate} (allowing {@code root} and {@code shell} installs).
 */
public final class ThemeStoreModuleEntry extends XposedModule {
  private static final String TAG = "EmberThemeStore";
  private volatile Method getProperty;
  private boolean systemInstalled;

  @Override
  public void onModuleLoaded(ModuleLoadedParam param) {
    // Some Vector boot paths load modules after onSystemServerStarting.
    if (param.isSystemServer()) installSystem(Thread.currentThread().getContextClassLoader());
  }

  @Override
  public void onSystemServerStarting(SystemServerStartingParam param) {
    installSystem(param.getClassLoader());
  }

  // Runs as a Vector module inside system_server, where an app's hidden-API restriction does not
  // apply; every lookup below is guarded, and a miss is logged and skipped.
  @android.annotation.SuppressLint("SoonBlockedPrivateApi")
  private synchronized void installSystem(ClassLoader cl) {
    if (systemInstalled || cl == null || !supported()) return;
    try {
      cl.loadClass("com.android.server.SystemServer");
    } catch (Throwable notServicesLoader) {
      return;
    }
    systemInstalled = true;

    List<String> installed = new ArrayList<>();
    List<String> skipped = new ArrayList<>();

    try {
      Class<?> pis = cl.loadClass("com.android.server.pm.PackageInstallerService");
      Method createSession =
          pis.getDeclaredMethod(
              "createSessionInternal",
              PackageInstaller.SessionParams.class,
              String.class,
              String.class,
              int.class,
              int.class);
      createSession.setAccessible(true);
      Field appPkgField = PackageInstaller.SessionParams.class.getDeclaredField("appPackageName");
      appPkgField.setAccessible(true);

      hook(createSession)
          .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
          .intercept(
              chain -> {
                boolean block = false;
                int callingUid = -1;
                String installerPkg = null;
                try {
                  if (on(ThemeStoreSettings.NO_UPDATE)) {
                    Object uidObj = chain.getArg(3);
                    callingUid = uidObj instanceof Integer ? (Integer) uidObj : -1;
                    if (ThemeStoreSettings.shouldBlockInstallerUid(callingUid)) {
                      Object paramsObj = chain.getArg(0);
                      String targetPkg =
                          paramsObj == null ? null : (String) appPkgField.get(paramsObj);
                      if (ThemeStoreSettings.isTargetPackage(targetPkg)) {
                        Object instObj = chain.getArg(1);
                        installerPkg = instObj == null ? null : String.valueOf(instObj);
                        block = true;
                      }
                    }
                  }
                } catch (Throwable t) {
                  note(Log.ERROR, "ThemeStore: createSessionInternal check failed", t);
                }
                if (block) {
                  note(
                      Log.INFO,
                      "ThemeStore: blocked createSession for "
                          + ThemeStoreSettings.PACKAGE
                          + " (uid="
                          + callingUid
                          + ", installer="
                          + installerPkg
                          + ")",
                      null);
                  throw new SecurityException("Blocked by Ember themestore.noupdate");
                }
                return chain.proceed();
              });
      installed.add("createSessionInternal");
    } catch (Throwable t) {
      note(Log.ERROR, "ThemeStore: createSessionInternal hook failed", t);
      skipped.add("createSessionInternal");
    }

    try {
      Class<?> sessionCls = cl.loadClass("com.android.server.pm.PackageInstallerSession");
      Method createInstalling =
          sessionCls.getDeclaredMethod("createInstallingSession", CompletableFuture.class);
      createInstalling.setAccessible(true);
      Method getPkgName = sessionCls.getDeclaredMethod("getPackageName");
      getPkgName.setAccessible(true);
      Method getInstallerUid = sessionCls.getDeclaredMethod("getInstallerUid");
      getInstallerUid.setAccessible(true);
      Field pkgLiteField = sessionCls.getDeclaredField("mPackageLite");
      pkgLiteField.setAccessible(true);
      Class<?> pmeCls = cl.loadClass("com.android.server.pm.PackageManagerException");
      Constructor<?> pmeCtor = pmeCls.getDeclaredConstructor(int.class, String.class);
      pmeCtor.setAccessible(true);

      hook(createInstalling)
          .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
          .intercept(
              chain -> {
                Object session = chain.getThisObject();
                int installerUid = -1;
                boolean shouldCheck = false;
                boolean blockBefore = false;
                try {
                  if (session != null && on(ThemeStoreSettings.NO_UPDATE)) {
                    Object uidObj = getInstallerUid.invoke(session);
                    installerUid = uidObj instanceof Integer ? (Integer) uidObj : -1;
                    if (ThemeStoreSettings.shouldBlockInstallerUid(installerUid)) {
                      shouldCheck = true;
                      if (isSessionTarget(session, getPkgName, pkgLiteField)) {
                        blockBefore = true;
                      }
                    }
                  }
                } catch (Throwable t) {
                  note(Log.ERROR, "ThemeStore: createInstallingSession pre-check failed", t);
                }
                if (blockBefore) {
                  throwBlockedInstall(pmeCtor, installerUid);
                }

                Object result = chain.proceed();

                boolean blockAfter = false;
                if (shouldCheck) {
                  try {
                    if (isSessionTarget(session, getPkgName, pkgLiteField)) {
                      blockAfter = true;
                    }
                  } catch (Throwable t) {
                    note(Log.ERROR, "ThemeStore: createInstallingSession post-check failed", t);
                  }
                }
                if (blockAfter) {
                  throwBlockedInstall(pmeCtor, installerUid);
                }
                return result;
              });
      installed.add("createInstallingSession");
    } catch (Throwable t) {
      note(Log.ERROR, "ThemeStore: createInstallingSession hook failed", t);
      skipped.add("createInstallingSession");
    }

    note(
        Log.INFO,
        "ThemeStore: ready in system ("
            + installed.size()
            + " hooks: "
            + (installed.isEmpty() ? "none" : String.join(", ", installed))
            + (skipped.isEmpty() ? "" : "; skipped: " + String.join(", ", skipped))
            + ")",
        null);
  }

  private boolean isSessionTarget(Object session, Method getPkgName, Field pkgLiteField)
      throws Exception {
    Object pkg = getPkgName.invoke(session);
    if (pkg instanceof String && ThemeStoreSettings.isTargetPackage((String) pkg)) {
      return true;
    }
    Object lite = pkgLiteField.get(session);
    if (lite != null) {
      Object litePkg = lite.getClass().getMethod("getPackageName").invoke(lite);
      if (litePkg instanceof String && ThemeStoreSettings.isTargetPackage((String) litePkg)) {
        return true;
      }
    }
    return false;
  }

  private void throwBlockedInstall(Constructor<?> pmeCtor, int installerUid) throws Throwable {
    note(
        Log.INFO,
        "ThemeStore: blocked install session for "
            + ThemeStoreSettings.PACKAGE
            + " (uid="
            + installerUid
            + ")",
        null);
    Throwable pme;
    try {
      pme =
          (Throwable)
              pmeCtor.newInstance(
                  ThemeStoreSettings.INSTALL_FAILED_ABORTED,
                  "Blocked by Ember themestore.noupdate");
    } catch (Throwable t) {
      // Never throw an unchecked RuntimeException inside createInstallingSession (PASSTHROUGH on
      // PackageInstaller's HandlerThread would crash system_server). Fail open instead.
      note(Log.ERROR, "ThemeStore: PackageManagerException construction failed; failing open", t);
      return;
    }
    throw pme;
  }

  @Override
  public void onPackageReady(PackageReadyParam param) {
    if (!param.isFirstPackage()) return;
    if (!ThemeStoreSettings.PACKAGE.equals(param.getPackageName())) return;
    if (!supported()) {
      note(Log.INFO, "ThemeStore: unsupported device/firmware, skipped", null);
      return;
    }

    boolean region = on(ThemeStoreSettings.REGION);
    boolean local = on(ThemeStoreSettings.LOCAL);
    boolean trial = on(ThemeStoreSettings.TRIAL);
    boolean noUpdate = on(ThemeStoreSettings.NO_UPDATE);
    if (!region && !local && !trial && !noUpdate) {
      note(Log.INFO, "ThemeStore: switches off", null);
      return;
    }

    ApplicationInfo info = param.getApplicationInfo();
    String sourceDir = info == null ? null : info.sourceDir;
    File apk = sourceDir == null ? null : new File(sourceDir);
    if (apk == null || !apk.isFile()) {
      note(Log.ERROR, "ThemeStore: APK path unavailable (" + sourceDir + ")", null);
      return;
    }

    ThemeAnchors.Result found;
    try {
      found = ThemeAnchors.scanApk(apk, region, local, trial, noUpdate);
    } catch (Throwable t) {
      note(Log.ERROR, "ThemeStore: DEX scan failed", t);
      return;
    }

    ClassLoader cl = param.getClassLoader();
    List<String> installed = new ArrayList<>();
    List<String> skipped = new ArrayList<>();

    if (region) {
      installRegionHooks(cl, found, installed, skipped);
    }
    if (local) {
      installLocalHooks(cl, found, installed, skipped);
    }
    if (trial) {
      installTrialHooks(cl, found, installed, skipped);
    }
    if (noUpdate) {
      installNoUpdateHooks(cl, found, installed, skipped);
    }

    String summary =
        "ThemeStore: ready ("
            + installed.size()
            + " hooks: "
            + (installed.isEmpty() ? "none" : String.join(", ", installed))
            + "; dex "
            + found.dexParsed
            + "/"
            + found.dexScanned
            + (skipped.isEmpty() ? "" : "; skipped: " + String.join(", ", skipped))
            + ")";
    note(Log.INFO, summary, null);
  }

  private void installRegionHooks(
      ClassLoader cl, ThemeAnchors.Result found, List<String> installed, List<String> skipped) {
    if (found.isChinaUser != null) {
      if (installMethodHook(
          cl,
          found.isChinaUser,
          chain -> on(ThemeStoreSettings.REGION) ? Boolean.TRUE : chain.proceed())) {
        installed.add("isChinaUser");
      } else {
        skipped.add("isChinaUser(reflect)");
      }
    } else {
      skipped.add("isChinaUser(" + found.isChinaUserHits + ")");
    }

    if (found.getCountry != null) {
      if (installMethodHook(
          cl,
          found.getCountry,
          chain -> on(ThemeStoreSettings.REGION) ? "CN" : chain.proceed())) {
        installed.add("getCountry");
      } else {
        skipped.add("getCountry(reflect)");
      }
    } else {
      skipped.add("getCountry(" + found.getCountryHits + ")");
    }

    if (found.isNotChinaUser != null) {
      if (installMethodHook(
          cl,
          found.isNotChinaUser,
          chain -> on(ThemeStoreSettings.REGION) ? Boolean.FALSE : chain.proceed())) {
        installed.add("isNotChinaUser");
      } else {
        skipped.add("isNotChinaUser(reflect)");
      }
    } else {
      skipped.add("isNotChinaUser(" + found.isNotChinaUserHits + ")");
    }
  }

  private void installLocalHooks(
      ClassLoader cl, ThemeAnchors.Result found, List<String> installed, List<String> skipped) {
    installKeyCheckHook(
        cl,
        "keyCheck(l)",
        found.keyCheckInner,
        found.keyCheckInnerDescIndex,
        found.keyCheckInnerHits,
        installed,
        skipped);
    installKeyCheckHook(
        cl,
        "keyCheck(k)",
        found.keyCheckOuter,
        found.keyCheckOuterDescIndex,
        found.keyCheckOuterHits,
        installed,
        skipped);
    installKeyCheckHook(
        cl,
        "keyCheck(m)",
        found.keyCheckAlt,
        found.keyCheckAltDescIndex,
        found.keyCheckAltHits,
        installed,
        skipped);
  }

  private void installKeyCheckHook(
      ClassLoader cl,
      String label,
      ThemeDex.MethodRef ref,
      int descIdx,
      int hits,
      List<String> installed,
      List<String> skipped) {
    if (ref != null && descIdx >= 0) {
      if (installMethodHook(
          cl,
          ref,
          chain -> {
            Object result = chain.proceed();
            if (!on(ThemeStoreSettings.LOCAL)) return result;
            if (result instanceof Integer
                && ThemeStoreSettings.isLocalKeyBypassCode((Integer) result)
                && chain.getArg(descIdx) != null) {
              return 0;
            }
            return result;
          })) {
        installed.add(label);
      } else {
        skipped.add(label + "(reflect)");
      }
    } else {
      skipped.add(label + "(" + hits + ")");
    }
  }

  private void installTrialHooks(
      ClassLoader cl, ThemeAnchors.Result found, List<String> installed, List<String> skipped) {
    if (found.startTrial != null) {
      if (installMethodHook(
          cl,
          found.startTrial,
          chain -> on(ThemeStoreSettings.TRIAL) ? null : chain.proceed())) {
        installed.add("startTrial");
      } else {
        skipped.add("startTrial(reflect)");
      }
    } else {
      skipped.add("startTrial(" + found.startTrialHits + ")");
    }

    if (found.checkTrial != null) {
      if (installMethodHook(
          cl,
          found.checkTrial,
          chain -> on(ThemeStoreSettings.TRIAL) ? null : chain.proceed())) {
        installed.add("checkTrial");
      } else {
        skipped.add("checkTrial(reflect)");
      }
    } else {
      skipped.add("checkTrial(" + found.checkTrialHits + ")");
    }

    XposedInterface.Hooker expireHooker =
        chain -> {
          if (on(ThemeStoreSettings.TRIAL)) {
            Object arg1 = chain.getArg(1);
            if (arg1 instanceof Intent
                && ThemeStoreSettings.isTrialExpireAction(((Intent) arg1).getAction())) {
              return null;
            }
          }
          return chain.proceed();
        };

    if (found.expireReceiver != null) {
      if (installMethodHook(cl, found.expireReceiver, expireHooker)) {
        installed.add("expireReceiver");
      } else {
        skipped.add("expireReceiver(reflect)");
      }
    } else if (found.expireReceiverHits == 0) {
      try {
        Class<?> cls = cl.loadClass(ThemeAnchors.EXPIRE_RECEIVER_CLASS);
        Method onReceive = cls.getDeclaredMethod("onReceive", Context.class, Intent.class);
        onReceive.setAccessible(true);
        installProtective(onReceive, expireHooker);
        installed.add("expireReceiver(class)");
      } catch (Throwable t) {
        note(Log.ERROR, "ThemeStore: expireReceiver fallback failed", t);
        skipped.add("expireReceiver(0)");
      }
    } else {
      skipped.add("expireReceiver(" + found.expireReceiverHits + ")");
    }
  }

  private void installNoUpdateHooks(
      ClassLoader cl, ThemeAnchors.Result found, List<String> installed, List<String> skipped) {
    installSimpleSuppressHook(
        cl, "upgradeCheck", found.upgradeCheck, found.upgradeCheckHits, null, installed, skipped);
    installSimpleSuppressHook(
        cl,
        "upgradeDownload",
        found.upgradeDownload,
        found.upgradeDownloadHits,
        Boolean.FALSE,
        installed,
        skipped);
    installSimpleSuppressHook(
        cl,
        "upgradeInstall",
        found.upgradeInstall,
        found.upgradeInstallHits,
        null,
        installed,
        skipped);
    installSimpleSuppressHook(
        cl,
        "playUpdateCheck",
        found.playUpdateCheck,
        found.playUpdateCheckHits,
        null,
        installed,
        skipped);
    installSimpleSuppressHook(
        cl,
        "playUpdateStart",
        found.playUpdateStart,
        found.playUpdateStartHits,
        Boolean.FALSE,
        installed,
        skipped);
  }

  private void installSimpleSuppressHook(
      ClassLoader cl,
      String label,
      ThemeDex.MethodRef ref,
      int hits,
      Object suppressedReturn,
      List<String> installed,
      List<String> skipped) {
    if (ref != null) {
      if (installMethodHook(
          cl,
          ref,
          chain -> on(ThemeStoreSettings.NO_UPDATE) ? suppressedReturn : chain.proceed())) {
        installed.add(label);
      } else {
        skipped.add(label + "(reflect)");
      }
    } else {
      skipped.add(label + "(" + hits + ")");
    }
  }

  private boolean installMethodHook(
      ClassLoader cl, ThemeDex.MethodRef ref, XposedInterface.Hooker hooker) {
    try {
      Method m = resolveMethod(cl, ref);
      if (Modifier.isAbstract(m.getModifiers()) || Modifier.isNative(m.getModifiers())) {
        return false;
      }
      installProtective(m, hooker);
      return true;
    } catch (Throwable t) {
      note(Log.ERROR, "ThemeStore: hook failed for " + ref.signature(), t);
      return false;
    }
  }

  private void installProtective(Method m, XposedInterface.Hooker hooker) {
    hook(m).setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE).intercept(hooker);
  }

  private static Method resolveMethod(ClassLoader cl, ThemeDex.MethodRef ref) throws Exception {
    Class<?> cls = resolveClass(cl, ref.owner);
    Class<?>[] params = new Class<?>[ref.params.length];
    for (int i = 0; i < ref.params.length; i++) params[i] = resolveClass(cl, ref.params[i]);
    Method m = cls.getDeclaredMethod(ref.name, params);
    m.setAccessible(true);
    return m;
  }

  private static Class<?> resolveClass(ClassLoader cl, String desc) throws ClassNotFoundException {
    switch (desc) {
      case "V":
        return void.class;
      case "Z":
        return boolean.class;
      case "B":
        return byte.class;
      case "C":
        return char.class;
      case "S":
        return short.class;
      case "I":
        return int.class;
      case "J":
        return long.class;
      case "F":
        return float.class;
      case "D":
        return double.class;
      default:
        if (desc.startsWith("[")) return Class.forName(desc.replace('/', '.'), false, cl);
        if (desc.startsWith("L") && desc.endsWith(";")) {
          return cl.loadClass(desc.substring(1, desc.length() - 1).replace('/', '.'));
        }
        throw new ClassNotFoundException(desc);
    }
  }

  private boolean on(String key) {
    return ThemeStoreSettings.enabled(key, getProp(key));
  }

  @android.annotation.SuppressLint("PrivateApi")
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

  @android.annotation.SuppressLint("PrivateApi")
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
