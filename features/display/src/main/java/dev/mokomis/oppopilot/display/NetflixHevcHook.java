// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.display;

import dev.mokomis.oppopilot.core.HookSupport;
import io.github.libxposed.api.XposedInterface;
import java.io.File;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Inside {@code com.netflix.mediaclient} only: enables Netflix's HEVC hardware codec gate when the
 * user opts in via {@link NetflixHdrSettings#HEVC_PROP}.
 *
 * <p>Netflix still runs its own {@code MediaCodecList} hardware/secure decoder verification and
 * Widevine L1 check afterwards; this hook only lifts the server-side {@code isHevcEnabled()} config
 * gate on OPD2515 so {@code c2.qti.hevc.decoder.secure} is exposed to Supported Hardware Codecs and
 * HEVC playback profiles.
 */
final class NetflixHevcHook {
  private NetflixHevcHook() {}

  static void install(
      XposedInterface xposed, ClassLoader cl, String sourceDir, NetflixSpoof.Logger log) {
    File apk = sourceDir == null ? null : new File(sourceDir);
    if (apk == null || !apk.isFile()) {
      log.error("Netflix HEVC hook skipped: APK path unavailable (" + sourceDir + ")", null);
      return;
    }

    NetflixHevcDex.Result scan;
    try {
      scan = NetflixHevcDex.scanApk(apk);
    } catch (Throwable t) {
      log.error("Netflix HEVC DEX scan failed", t);
      return;
    }

    if (scan.target == null) {
      log.info(
          "Netflix HEVC hook skipped: anchors unmatched (impl="
              + scan.implHits
              + ", method="
              + scan.methodHits
              + ", concrete="
              + scan.concreteVerified
              + ", dex="
              + scan.dexParsed
              + "/"
              + scan.dexScanned
              + ")");
      return;
    }

    try {
      Class<?> cls = cl.loadClass(scan.target.implClassName());
      Method m = cls.getDeclaredMethod(scan.target.methodName);
      int mods = m.getModifiers();
      if (Modifier.isStatic(mods)
          || Modifier.isAbstract(mods)
          || Modifier.isNative(mods)
          || m.getReturnType() != boolean.class) {
        log.info("Netflix HEVC hook skipped: unexpected target modifiers/return on " + scan.target.signature());
        return;
      }
      m.setAccessible(true);
      AtomicBoolean loggedFirstCall = new AtomicBoolean(false);
      String sig = scan.target.signature();
      xposed
          .hook(m)
          .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
          .intercept(
              chain -> {
                if (!NetflixHdrSettings.hevcEnabled(
                    HookSupport.getProp(NetflixHdrSettings.HEVC_PROP))) {
                  return chain.proceed();
                }
                if (loggedFirstCall.compareAndSet(false, true)) {
                  Object original = chain.proceed();
                  log.info(
                      "Netflix HEVC override active: "
                          + sig
                          + " (original="
                          + original
                          + " -> true)");
                }
                return Boolean.TRUE;
              });
      log.info(
          "Netflix HEVC hook installed: "
              + sig
              + " (dex "
              + scan.dexParsed
              + "/"
              + scan.dexScanned
              + ")");
    } catch (Throwable t) {
      log.error("Netflix HEVC hook install failed for " + scan.target.signature(), t);
    }
  }
}
