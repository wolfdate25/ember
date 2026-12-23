// SPDX-License-Identifier: GPL-3.0-only
// Granular-volume hook adapted from GranularVolume (local module); volume-up suppressor is new.
package dev.mokomis.oppopilot.audio.hook;

import android.util.Log;
import android.view.KeyEvent;
import dev.mokomis.oppopilot.audio.AudioSettings;
import dev.mokomis.oppopilot.core.Firmware;
import io.github.libxposed.api.XposedInterface;
import io.github.libxposed.api.XposedModule;
import java.lang.reflect.Method;

/**
 * system_server audio hooks, loaded by Vector as part of Ember's module (scope: System Framework).
 * Both hooks are always installed and read their {@code persist.ember.audio.*} property live, so the
 * Audio-page toggles and the quick-settings tile take effect without a reboot once this has loaded.
 *
 * <ul>
 *   <li><b>Granular volume:</b> ColorOS forces a 100-unit media key step (≈16 presses for the whole
 *       range). When {@code steps} is set, rescale that one step so the range is covered in that many
 *       presses instead.
 *   <li><b>Disable Volume-Up:</b> when {@code volup} is on, drop the Volume-Up key in system_server,
 *       so a telescopic controller resting on the badly-placed button can't keep raising the volume.
 * </ul>
 */
public final class AudioModuleEntry extends XposedModule {
  private static final String TAG = "EmberAudio";
  private static final int STREAM_MUSIC = 3, OPLUS_FORCED_STEP = 100;

  private boolean installed;
  private Method getProperty;

  @Override
  public void onModuleLoaded(ModuleLoadedParam param) {
    // Some Vector boot paths load modules after the system-server lifecycle event.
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
    installGranularVolume(cl);
    installVolumeUpSuppressor(cl);
    note(Log.INFO, "Ember audio hooks ready in system", null);
  }

  // ---- Granular media volume ----

  private void installGranularVolume(ClassLoader cl) {
    try {
      Class<?> audioService = cl.loadClass("com.android.server.audio.AudioService");
      Method rescale =
          audioService.getDeclaredMethod("rescaleStep", int.class, int.class, int.class);
      rescale.setAccessible(true);
      hook(rescale)
          .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
          .intercept(
              chain -> {
                int steps = setting(AudioSettings.STEPS);
                Object a0 = chain.getArg(0), a2 = chain.getArg(2);
                if (steps <= 0
                    || !(a0 instanceof Integer)
                    || !(a2 instanceof Integer)
                    || (Integer) a0 != OPLUS_FORCED_STEP
                    || (Integer) a2 != STREAM_MUSIC) return chain.proceed();
                int maxIndex;
                try {
                  Method m =
                      chain
                          .getThisObject()
                          .getClass()
                          .getMethod("getMaxVssVolumeForStream", int.class);
                  m.setAccessible(true);
                  maxIndex = (int) m.invoke(chain.getThisObject(), STREAM_MUSIC);
                } catch (Throwable t) {
                  maxIndex = 1600;
                }
                if (maxIndex <= 0) return chain.proceed();
                int step = Math.max(1, Math.round(maxIndex / (float) steps));
                // Source and alias stream are the same range for music; rescaleStep(step,3,3)=step.
                Object[] args = chain.getArgs().toArray();
                args[0] = step;
                args[1] = STREAM_MUSIC;
                return chain.proceed(args);
              });
      note(Log.INFO, "granular-volume hook installed", null);
    } catch (Throwable t) {
      note(Log.ERROR, "granular-volume hook failed", t);
    }
  }

  // ---- Disable Volume-Up key ----

  private void installVolumeUpSuppressor(ClassLoader cl) {
    Class<?> pwm;
    try {
      pwm = cl.loadClass("com.android.server.policy.PhoneWindowManager");
    } catch (Throwable t) {
      note(Log.ERROR, "PhoneWindowManager not found; volume-up suppressor not installed", t);
      return;
    }
    int n = 0;
    for (Method m : pwm.getDeclaredMethods()) {
      if (!m.getName().equals("interceptKeyBeforeQueueing") || m.getReturnType() != int.class)
        continue;
      Class<?>[] p = m.getParameterTypes();
      if (p.length < 1 || !p[0].equals(KeyEvent.class)) continue;
      m.setAccessible(true);
      hook(m)
          .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
          .intercept(
              chain -> {
                if (setting(AudioSettings.VOLUP) == 1) {
                  Object a0 = chain.getArg(0);
                  if (a0 instanceof KeyEvent
                      && ((KeyEvent) a0).getKeyCode() == KeyEvent.KEYCODE_VOLUME_UP) {
                    // Consume: skip the policy's handling, don't pass to apps → the key is dead.
                    return 0;
                  }
                }
                return chain.proceed();
              });
      n++;
    }
    if (n == 0) note(Log.ERROR, "no interceptKeyBeforeQueueing(KeyEvent, ...) found", null);
    else note(Log.INFO, "volume-up suppressor installed (" + n + ")", null);
  }

  // ---- Shared ----

  /** The value Ember saved for a key; unset/unreadable/invalid reads as the default. */
  private int setting(String key) {
    String raw = "";
    try {
      Method get = getProperty;
      if (get == null) {
        get =
            Class.forName("android.os.SystemProperties")
                .getMethod("get", String.class, String.class);
        getProperty = get;
      }
      raw = (String) get.invoke(null, key, "");
    } catch (Throwable ignored) {
    }
    return AudioSettings.value(key, raw);
  }

  /** Logs through Vector (null tag → VectorContext with the module name), falling back to logcat. */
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
