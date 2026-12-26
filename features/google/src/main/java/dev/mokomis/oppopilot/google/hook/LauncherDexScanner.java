// SPDX-License-Identifier: GPL-3.0-only
// Structural DEX anchor design adapted from zopulus/coogle NavigationBinding & GateBinding
// (GPL-3.0, see THIRD_PARTY_NOTICES.md).
package dev.mokomis.oppopilot.google.hook;

import dev.mokomis.oppopilot.core.DexReader;
import dev.mokomis.oppopilot.core.DexReader.FieldRef;
import dev.mokomis.oppopilot.core.DexReader.MethodRef;
import java.io.File;
import java.lang.reflect.*;
import java.util.*;

/**
 * Pure-Java DEX structural resolver for R8-obfuscated ColorOS 17.0.1+ {@code OplusLauncher.apk}.
 *
 * <p>On tablets (OPPO Pad Mini), the bottom gesture bar lives in Launcher's Taskbar rather than
 * SystemUI's NavigationBar, and ColorOS 17.0.1 obfuscates {@code FeatureOption} and
 * {@code OplusCuiInputConsumer}. This scanner reads the launcher APK's DEX files once at startup
 * via {@link DexReader} using unobfuscated anchors ({@code OplusHideNavHandleController$INSTANCE},
 * log strings, and framework signatures) to bind the renamed gates, starter, long-press listener,
 * and callers to deoptimize — with zero native libraries or external dependencies.
 */
final class LauncherDexScanner {
  private LauncherDexScanner() {}

  private static final String HANDLE_DESC =
      "Lcom/android/launcher3/circlesearch/OplusHideNavHandleController$INSTANCE;";
  private static final String HANDLE_METHOD = "isSupportCircleToSearchHandle";
  private static final String STR_START = "startCircleToSearch, type: ";
  private static final String STR_CORNER = "circle_to_search_corner_assist_enable_navi";
  private static final String STR_CUI_CHECK = "cui not response, isCUISupport: ";
  private static final String STR_CUI_LONG_PRESS = "cui onLongPress";

  static final class Result {
    final Method circleGate;
    final Method hiddenGate;
    final Method geminiGate;
    final Method handleSupport;
    final Method cuiSupportGate;
    final Method cuiStarter;
    final Method cuiLongPress;
    final Class<?> cuiConsumerClass;
    final Field navHolder;
    final Method navHolderGet;
    final List<Method> navPredicates;
    final List<Executable> callers;

    Result(
        Method circleGate,
        Method hiddenGate,
        Method geminiGate,
        Method handleSupport,
        Method cuiSupportGate,
        Method cuiStarter,
        Method cuiLongPress,
        Class<?> cuiConsumerClass,
        Field navHolder,
        Method navHolderGet,
        List<Method> navPredicates,
        List<Executable> callers) {
      this.circleGate = circleGate;
      this.hiddenGate = hiddenGate;
      this.geminiGate = geminiGate;
      this.handleSupport = handleSupport;
      this.cuiSupportGate = cuiSupportGate;
      this.cuiStarter = cuiStarter;
      this.cuiLongPress = cuiLongPress;
      this.cuiConsumerClass = cuiConsumerClass;
      this.navHolder = navHolder;
      this.navHolderGet = navHolderGet;
      this.navPredicates = navPredicates;
      this.callers = callers;
    }

    boolean navEligible() throws Exception {
      if (navHolder == null || navHolderGet == null || navPredicates.size() != 3) return false;
      Object nav = navHolderGet.invoke(navHolder.get(null));
      if (nav == null) return false;
      for (Method pred : navPredicates) {
        if (!Boolean.TRUE.equals(pred.invoke(nav))) return false;
      }
      return true;
    }
  }

  static Result resolve(ClassLoader cl) {
    File apk = findApkFile(cl);
    if (apk == null || !apk.isFile()) {
      HookEnv.info("launcher APK path unavailable for DEX scan");
      return null;
    }
    try {
      List<DexScan> scans = new ArrayList<>();
      for (byte[] raw : DexReader.readApkDexBytes(apk)) {
        DexScan parsed = parseDex(raw);
        if (parsed != null) scans.add(parsed);
      }
      if (scans.isEmpty()) return null;

      MethodScan handleScan = null;
      List<MethodScan> starters = new ArrayList<>();
      List<MethodScan> observers = new ArrayList<>();
      List<MethodScan> cuiChecks = new ArrayList<>();
      List<MethodScan> longPresses = new ArrayList<>();

      for (DexScan ds : scans) {
        if (ds.handleScan != null) handleScan = ds.handleScan;
        starters.addAll(ds.starters);
        observers.addAll(ds.observers);
        cuiChecks.addAll(ds.cuiChecks);
        longPresses.addAll(ds.longPresses);
      }

      if (handleScan == null || starters.size() != 1) {
        HookEnv.info(
            "launcher DEX anchors incomplete (handle="
                + (handleScan != null)
                + " starters="
                + starters.size()
                + ")");
        return null;
      }

      List<MethodRef> hiddenRefs = filterZeroBool(handleScan.staticInvokes, null);
      List<MethodRef> predRefs = filterZeroBool(handleScan.instanceInvokes, null);
      if (hiddenRefs.size() != 1 || predRefs.size() != 3) return null;
      MethodRef hiddenRef = hiddenRefs.get(0);
      String featuresDesc = hiddenRef.owner;
      String navDesc = predRefs.get(0).owner;
      for (MethodRef p : predRefs) if (!navDesc.equals(p.owner)) return null;

      List<FieldRef> holderRefs = new ArrayList<>();
      for (FieldRef f : handleScan.sgets) {
        if (navDesc.equals(f.owner)) holderRefs.add(f);
      }
      if (holderRefs.size() != 1) return null;

      MethodScan starterScan = starters.get(0);
      List<MethodRef> circleRefs = filterZeroBool(starterScan.staticInvokes, featuresDesc);
      if (circleRefs.size() != 1) return null;
      MethodRef circleRef = circleRefs.get(0);

      MethodRef geminiRef = null;
      if (observers.size() == 1) {
        List<MethodRef> geminiRefs = filterZeroBool(observers.get(0).staticInvokes, featuresDesc);
        if (geminiRefs.size() == 1) geminiRef = geminiRefs.get(0);
      }

      MethodRef cuiSupportRef = null;
      if (cuiChecks.size() == 1) {
        List<MethodRef> allCuiCalls = new ArrayList<>(cuiChecks.get(0).staticInvokes);
        allCuiCalls.addAll(cuiChecks.get(0).instanceInvokes);
        List<MethodRef> supportRefs = filterZeroBool(allCuiCalls, starterScan.self.owner);
        if (supportRefs.size() == 1) cuiSupportRef = supportRefs.get(0);
      }

      MethodScan lpScan = longPresses.size() == 1 ? longPresses.get(0) : null;
      String consumerDesc = null;
      if (lpScan != null) {
        for (MethodRef call : lpScan.instanceInvokes) {
          if (!call.owner.startsWith("Landroid/")
              && !call.owner.startsWith("Ljava/")
              && call.params.length == 1
              && "Landroid/view/MotionEvent;".equals(call.params[0])
              && "V".equals(call.ret)) {
            consumerDesc = call.owner;
            break;
          }
        }
      }

      Set<MethodRef> targetGates = new HashSet<>();
      targetGates.add(circleRef);
      targetGates.add(hiddenRef);
      targetGates.add(handleScan.self);
      if (geminiRef != null) targetGates.add(geminiRef);
      if (cuiSupportRef != null) targetGates.add(cuiSupportRef);

      Set<MethodRef> callerRefs = new LinkedHashSet<>();
      for (DexScan ds : scans) ds.collectCallers(targetGates, callerRefs);

      Method circleMethod = resolveMethod(cl, circleRef);
      Method hiddenMethod = resolveMethod(cl, hiddenRef);
      Method geminiMethod = geminiRef == null ? null : resolveMethod(cl, geminiRef);
      Method handleMethod = resolveMethod(cl, handleScan.self);
      Method cuiSupportMethod = cuiSupportRef == null ? null : resolveMethod(cl, cuiSupportRef);
      Method cuiStarterMethod = resolveMethod(cl, starterScan.self);
      Method cuiLongPressMethod = lpScan == null ? null : resolveMethod(cl, lpScan.self);
      Class<?> consumerClass = consumerDesc == null ? null : resolveClass(cl, consumerDesc);

      Field navHolder = resolveField(cl, holderRefs.get(0));
      Method navHolderGet = navHolder.getType().getMethod("get");
      navHolderGet.setAccessible(true);
      List<Method> navPreds = new ArrayList<>();
      for (MethodRef p : predRefs) navPreds.add(resolveMethod(cl, p));

      List<Executable> callers = new ArrayList<>();
      for (MethodRef cr : callerRefs) {
        try {
          Executable ex = resolveExecutable(cl, cr);
          if (ex != null
              && !Modifier.isAbstract(ex.getModifiers())
              && !Modifier.isNative(ex.getModifiers())) {
            callers.add(ex);
          }
        } catch (Throwable ignored) {
        }
      }

      return new Result(
          circleMethod,
          hiddenMethod,
          geminiMethod,
          handleMethod,
          cuiSupportMethod,
          cuiStarterMethod,
          cuiLongPressMethod,
          consumerClass,
          navHolder,
          navHolderGet,
          navPreds,
          callers);
    } catch (Throwable t) {
      HookEnv.error("launcher DEX scan failed", t);
      return null;
    }
  }

  @android.annotation.SuppressLint({"BlockedPrivateApi", "PrivateApi", "DiscouragedPrivateApi"})
  private static File findApkFile(ClassLoader cl) {
    try {
      Object pathList =
          HookEnv.field(Class.forName("dalvik.system.BaseDexClassLoader"), "pathList").get(cl);
      Object[] elements =
          (Object[]) HookEnv.field(pathList.getClass(), "dexElements").get(pathList);
      if (elements != null) {
        for (Object el : elements) {
          if (el == null) continue;
          Field pathField = HookEnv.field(el.getClass(), "path");
          Object p = pathField == null ? null : pathField.get(el);
          if (p instanceof File && ((File) p).getName().endsWith(".apk") && ((File) p).isFile()) {
            return (File) p;
          }
        }
      }
    } catch (Throwable ignored) {
    }
    File fallback = new File("/system_ext/priv-app/OplusLauncher/OplusLauncher.apk");
    return fallback.isFile() ? fallback : null;
  }

  private static List<MethodRef> filterZeroBool(List<MethodRef> list, String ownerFilter) {
    List<MethodRef> out = new ArrayList<>();
    for (MethodRef m : list) {
      if (m.params.length == 0
          && "Z".equals(m.ret)
          && (ownerFilter == null || ownerFilter.equals(m.owner))
          && !out.contains(m)) {
        out.add(m);
      }
    }
    return out;
  }

  private static final class MethodScan {
    final MethodRef self;
    final List<MethodRef> staticInvokes;
    final List<MethodRef> instanceInvokes;
    final List<FieldRef> sgets;

    MethodScan(
        MethodRef self,
        List<MethodRef> staticInvokes,
        List<MethodRef> instanceInvokes,
        List<FieldRef> sgets) {
      this.self = self;
      this.staticInvokes = staticInvokes;
      this.instanceInvokes = instanceInvokes;
      this.sgets = sgets;
    }
  }

  private static final class DexScan {
    final DexReader dex;
    MethodScan handleScan;
    final List<MethodScan> starters = new ArrayList<>();
    final List<MethodScan> observers = new ArrayList<>();
    final List<MethodScan> cuiChecks = new ArrayList<>();
    final List<MethodScan> longPresses = new ArrayList<>();

    DexScan(DexReader dex) {
      this.dex = dex;
    }

    void collectCallers(Set<MethodRef> targets, Set<MethodRef> out) {
      BitSet targetIds = new BitSet(dex.methSize);
      boolean any = false;
      for (MethodRef t : targets) {
        int id = dex.findMethodId(t.owner, t.name, t.params, t.ret);
        if (id >= 0) {
          targetIds.set(id);
          any = true;
        }
      }
      if (!any) return;
      int clinitSid = dex.findStringId("<clinit>");
      dex.forEachClass(
          (classTypeIdx, accessFlags, interfacesOff, srcStrIdx, cdOff) ->
              dex.forEachMethod(
                  cdOff,
                  (mid, access, codeOff) -> {
                    if (dex.methodNameIdx(mid) == clinitSid) return;
                    boolean[] hit = {false};
                    dex.scanCode(
                        codeOff,
                        new DexReader.CodeVisitor() {
                          @Override
                          public void onInvoke(int op, int invMid) {
                            if (targetIds.get(invMid)) hit[0] = true;
                          }

                          @Override
                          public boolean stop() {
                            return hit[0];
                          }
                        });
                    if (hit[0]) {
                      MethodRef self = dex.methodRef(mid);
                      if (self != null) out.add(self);
                    }
                  }));
    }
  }

  private static DexScan parseDex(byte[] raw) {
    DexReader dex = DexReader.parse(raw);
    if (dex == null) return null;

    int sidStart = dex.findStringId(STR_START);
    int sidCorner = dex.findStringId(STR_CORNER);
    int sidCuiCheck = dex.findStringId(STR_CUI_CHECK);
    int sidCuiLp = dex.findStringId(STR_CUI_LONG_PRESS);
    int handleMid = dex.findMethodId(HANDLE_DESC, HANDLE_METHOD, new String[0], "Z");
    if (handleMid < 0 && sidStart < 0 && sidCorner < 0 && sidCuiCheck < 0 && sidCuiLp < 0) {
      return new DexScan(dex);
    }

    int boolTid = dex.findTypeId("Z");
    int intTid = dex.findTypeId("I");
    int voidTid = dex.findTypeId("V");
    int ctxTid = dex.findTypeId("Landroid/content/Context;");
    int motionTid = dex.findTypeId("Landroid/view/MotionEvent;");
    int onLongPressSid = dex.findStringId("onLongPress");

    int[] starterParams = (intTid >= 0 && ctxTid >= 0) ? new int[] {intTid, ctxTid} : null;
    int[] observerParams = ctxTid >= 0 ? new int[] {ctxTid} : null;
    int[] motionParams = motionTid >= 0 ? new int[] {motionTid} : null;

    DexScan scan = new DexScan(dex);
    dex.forEachClass(
        (classTypeIdx, accessFlags, interfacesOff, srcStrIdx, cdOff) ->
            dex.forEachMethod(
                cdOff,
                (mid, access, codeOff) -> {
                  int pid = dex.methodProtoIdx(mid);
                  boolean isHandle = mid == handleMid;
                  boolean maybeStarter =
                      sidStart >= 0
                          && starterParams != null
                          && voidTid >= 0
                          && dex.protoMatches(pid, starterParams, voidTid);
                  boolean maybeObserver =
                      sidCorner >= 0
                          && observerParams != null
                          && intTid >= 0
                          && dex.protoMatches(pid, observerParams, intTid);
                  boolean maybeCuiCheck =
                      sidCuiCheck >= 0
                          && boolTid >= 0
                          && dex.protoRetTypeIdx(pid) == boolTid;
                  boolean maybeLongPress =
                      sidCuiLp >= 0
                          && onLongPressSid >= 0
                          && motionParams != null
                          && dex.methodNameIdx(mid) == onLongPressSid
                          && dex.protoParamCount(pid) == 1
                          && dex.protoParamTypeIdx(pid, 0) == motionTid;
                  if (!isHandle
                      && !maybeStarter
                      && !maybeObserver
                      && !maybeCuiCheck
                      && !maybeLongPress) {
                    return;
                  }

                  int mask = scanStrings(dex, codeOff, sidStart, sidCorner, sidCuiCheck, sidCuiLp);
                  boolean hitStart = maybeStarter && (mask & 1) != 0;
                  boolean hitObs = maybeObserver && (mask & 2) != 0;
                  boolean hitCui = maybeCuiCheck && (mask & 4) != 0;
                  boolean hitLp = maybeLongPress && (mask & 8) != 0;
                  if (!isHandle && !hitStart && !hitObs && !hitCui && !hitLp) return;

                  MethodRef self = dex.methodRef(mid);
                  if (self == null) return;
                  MethodScan full = fullScan(dex, codeOff, self);
                  if (isHandle) scan.handleScan = full;
                  if (hitStart) scan.starters.add(full);
                  if (hitObs) scan.observers.add(full);
                  if (hitCui) scan.cuiChecks.add(full);
                  if (hitLp) scan.longPresses.add(full);
                }));
    return scan;
  }

  private static int scanStrings(DexReader dex, int codeOff, int s0, int s1, int s2, int s3) {
    int[] mask = {0};
    dex.scanCode(
        codeOff,
        new DexReader.CodeVisitor() {
          @Override
          public void onString(int sid) {
            if (sid == s0) mask[0] |= 1;
            else if (sid == s1) mask[0] |= 2;
            else if (sid == s2) mask[0] |= 4;
            else if (sid == s3) mask[0] |= 8;
          }
        });
    return mask[0];
  }

  private static MethodScan fullScan(DexReader dex, int codeOff, MethodRef self) {
    Set<MethodRef> statics = new LinkedHashSet<>();
    Set<MethodRef> instances = new LinkedHashSet<>();
    Set<FieldRef> sgets = new LinkedHashSet<>();
    dex.scanCode(
        codeOff,
        new DexReader.CodeVisitor() {
          @Override
          public void onInvoke(int op, int mid) {
            MethodRef ref = dex.methodRef(mid);
            if (ref == null) return;
            if (op == 0x71 || op == 0x77) statics.add(ref);
            else instances.add(ref);
          }

          @Override
          public void onSget(int fid) {
            FieldRef ref = dex.fieldRef(fid);
            if (ref != null) sgets.add(ref);
          }
        });
    return new MethodScan(
        self, new ArrayList<>(statics), new ArrayList<>(instances), new ArrayList<>(sgets));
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

  private static Class<?>[] resolveParams(ClassLoader cl, String[] descs)
      throws ClassNotFoundException {
    Class<?>[] out = new Class<?>[descs.length];
    for (int i = 0; i < descs.length; i++) out[i] = resolveClass(cl, descs[i]);
    return out;
  }

  private static Method resolveMethod(ClassLoader cl, MethodRef ref) throws Exception {
    Class<?> c = resolveClass(cl, ref.owner);
    Method m = c.getDeclaredMethod(ref.name, resolveParams(cl, ref.params));
    m.setAccessible(true);
    return m;
  }

  private static Executable resolveExecutable(ClassLoader cl, MethodRef ref) throws Exception {
    Class<?> c = resolveClass(cl, ref.owner);
    Class<?>[] ps = resolveParams(cl, ref.params);
    if ("<init>".equals(ref.name)) {
      Constructor<?> ctor = c.getDeclaredConstructor(ps);
      ctor.setAccessible(true);
      return ctor;
    }
    Method m = c.getDeclaredMethod(ref.name, ps);
    m.setAccessible(true);
    return m;
  }

  private static Field resolveField(ClassLoader cl, FieldRef ref) throws Exception {
    Class<?> c = resolveClass(cl, ref.owner);
    Field f = c.getDeclaredField(ref.name);
    f.setAccessible(true);
    return f;
  }
}
