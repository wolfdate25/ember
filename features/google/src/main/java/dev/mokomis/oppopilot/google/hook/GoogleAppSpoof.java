// SPDX-License-Identifier: GPL-3.0-only
// Adapted from ColorCTS ModuleMain.spoofDevice (MIT, see THIRD_PARTY_LICENSE_COLORCTS.txt).
package dev.mokomis.oppopilot.google.hook;

import android.content.res.Resources;
import android.os.Build;
import java.lang.reflect.*;
import java.util.*;
import org.lsposed.hiddenapibypass.HiddenApiBypass;

/**
 * Inside the Google app only: report a Pixel, so the app offers Circle to Search on this device.
 * Nothing outside the Google app's processes sees the change.
 */
final class GoogleAppSpoof {
  private GoogleAppSpoof() {}

  static void install(ClassLoader cl) {
    boolean tablet = Resources.getSystem().getConfiguration().smallestScreenWidthDp >= 600;
    String model = tablet ? "Pixel Tablet" : "Pixel 9 Pro";
    String device = tablet ? "tangorpro" : "caiman";

    // 1. android.os.Build fields. Android 17's Field.set() refuses static finals, so write the
    //    static slot directly: on ART a static field's base object is its Class, and
    //    java.lang.reflect.Field holds the slot offset in its `offset` field.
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
      Method put = unsafeClass.getMethod("putObjectVolatile", Object.class, long.class, Object.class);
      Map<String, String> values = new LinkedHashMap<>();
      values.put("MANUFACTURER", "Google");
      values.put("BRAND", "google");
      values.put("MODEL", model);
      values.put("DEVICE", device);
      values.put("PRODUCT", device);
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
      HookEnv.error("Pixel identity (Build) failed", t);
    }

    // 2. Direct SystemProperties reads of ro.product.* in this process.
    try {
      Map<String, String> props = new HashMap<>();
      for (String part :
          new String[] {"", "system.", "vendor.", "product.", "odm.", "system_ext.", "bootimage."}) {
        props.put("ro.product." + part + "manufacturer", "Google");
        props.put("ro.product." + part + "brand", "google");
        props.put("ro.product." + part + "model", model);
        props.put("ro.product." + part + "device", device);
        props.put("ro.product." + part + "name", device);
      }
      for (Method m : cl.loadClass("android.os.SystemProperties").getDeclaredMethods())
        if (m.getName().equals("get")
            && m.getParameterCount() > 0
            && m.getParameterTypes()[0] == String.class)
          HookEnv.hook(
              m,
              chain -> {
                String v = props.get(chain.getArg(0));
                return v != null ? v : chain.proceed();
              });
    } catch (Throwable t) {
      HookEnv.error("Pixel identity (properties) failed", t);
    }
  }
}
