// SPDX-License-Identifier: GPL-3.0-only
// Build-field write pattern adapted from GoogleAppSpoof (ColorCTS, MIT).
package dev.mokomis.oppopilot.display;

import android.os.Build;
import io.github.libxposed.api.XposedInterface;
import java.lang.reflect.*;
import java.util.*;
import org.lsposed.hiddenapibypass.HiddenApiBypass;

/**
 * Inside {@code com.netflix.mediaclient} only: report a Netflix HDR-certified device identity so
 * Netflix's ESN/deviceConfig lookup can unlock HDR10 / Dolby Vision while keeping this device's
 * real hardware Widevine L1 TEE session. Nothing outside Netflix's process sees the change.
 */
final class NetflixSpoof {
  private NetflixSpoof() {}

  interface Logger {
    void info(String message);

    void error(String message, Throwable t);
  }

  static void install(
      XposedInterface xposed,
      ClassLoader cl,
      NetflixHdrSettings.Profile profile,
      Logger log) {
    // 1. android.os.Build static final fields. Android 17's Field.set() refuses static finals, so
    //    write the static slot directly via Unsafe + ART's Field.offset.
    try {
      HiddenApiBypass.addHiddenApiExemptions("");
      Field offset = null;
      for (Field f : HiddenApiBypass.getInstanceFields(Field.class))
        if (f.getName().equals("offset")) offset = f;
      if (offset == null) throw new NoSuchFieldException("Field.offset");
      offset.setAccessible(true);
      Class<?> unsafeClass = Class.forName("sun.misc.Unsafe");
      Object unsafe = null;
      for (Field f : unsafeClass.getDeclaredFields())
        if (f.getType() == unsafeClass && Modifier.isStatic(f.getModifiers())) {
          f.setAccessible(true);
          unsafe = f.get(null);
        }
      if (unsafe == null) throw new IllegalStateException("Unsafe instance not found");
      Method put =
          unsafeClass.getMethod("putObjectVolatile", Object.class, long.class, Object.class);
      Map<String, String> values = new LinkedHashMap<>();
      values.put("MANUFACTURER", profile.manufacturer);
      values.put("BRAND", profile.brand);
      values.put("MODEL", profile.model);
      values.put("DEVICE", profile.device);
      values.put("PRODUCT", profile.product);
      for (Map.Entry<String, String> e : values.entrySet()) {
        Field f = Build.class.getDeclaredField(e.getKey());
        Object rawOffset = offset.get(f);
        if (!(rawOffset instanceof Integer)) {
          throw new IllegalStateException("Unexpected Field.offset type for " + e.getKey());
        }
        long fieldOffset = Integer.toUnsignedLong((Integer) rawOffset);
        if (fieldOffset == 0L || fieldOffset > 65536L) {
          throw new IllegalStateException("Implausible Build field offset: " + fieldOffset);
        }
        put.invoke(unsafe, Build.class, fieldOffset, e.getValue());
      }
    } catch (Throwable t) {
      log.error("Netflix HDR identity (Build) failed", t);
    }

    // 2. Direct SystemProperties.get reads of ro.product.* / ro.build.product inside Netflix.
    //    Stock ro.netflix.bsp_rev is intentionally left untouched so it matches the hardware
    //    Widevine TEE systemId (spoofing a mismatched BSP downgrades Netflix to Widevine L3).
    try {
      Map<String, String> props = new HashMap<>();
      for (String part :
          new String[] {"", "system.", "vendor.", "product.", "odm.", "system_ext.", "bootimage."}) {
        props.put("ro.product." + part + "manufacturer", profile.manufacturer);
        props.put("ro.product." + part + "brand", profile.brand);
        props.put("ro.product." + part + "model", profile.model);
        props.put("ro.product." + part + "device", profile.device);
        props.put("ro.product." + part + "name", profile.product);
      }
      props.put("ro.build.product", profile.device);
      Class<?> sp = cl.loadClass("android.os.SystemProperties");
      for (Method m : sp.getDeclaredMethods()) {
        if (m.getName().equals("get")
            && m.getParameterCount() > 0
            && m.getParameterTypes()[0] == String.class) {
          xposed
              .hook(m)
              .setExceptionMode(XposedInterface.ExceptionMode.PROTECTIVE)
              .intercept(
                  chain -> {
                    String v = props.get(chain.getArg(0));
                    return v != null ? v : chain.proceed();
                  });
        }
      }
      log.info(
          "Netflix HDR spoof active: "
              + profile.id
              + " ("
              + profile.manufacturer
              + "/"
              + profile.model
              + ")");
    } catch (Throwable t) {
      log.error("Netflix HDR identity (properties) failed", t);
    }
  }
}
