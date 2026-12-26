// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.display;

import dev.mokomis.oppopilot.core.DexReader;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Pure-Java read-only DEX structural resolver for Netflix's obfuscated HEVC enablement gate.
 *
 * <p>Rather than hardcoding R8-obfuscated names, this scanner locates the exact implementation
 * class and zero-arg {@code ()Z} method from two stable unobfuscated anchors:
 *
 * <ol>
 *   <li>Class whose {@code <clinit>} references {@code "ConfiguredDeviceCapabilitiesImpl"} (gives
 *       the concrete implementation class and its capability interface).
 *   <li>Method referencing both {@code "isHevcEnabled"} and {@code "enableHdr10"} whose most recent
 *       zero-arg {@code ()Z} call before {@code "isHevcEnabled"} targets that interface or
 *       implementation class.
 * </ol>
 *
 * <p>Requires a unique match on both anchors and verifies a concrete non-static {@code ()Z}
 * declaration on the implementation class; any ambiguity returns a {@code null} target so the hook
 * fails safely closed.
 */
public final class NetflixHevcDex {
  private NetflixHevcDex() {}

  static final String ANCHOR_IMPL = "ConfiguredDeviceCapabilitiesImpl";
  static final String ANCHOR_HEVC = "isHevcEnabled";
  static final String ANCHOR_HDR10 = "enableHdr10";

  private static final byte[] ANCHOR_IMPL_BYTES = ANCHOR_IMPL.getBytes(StandardCharsets.UTF_8);
  private static final byte[] ANCHOR_HEVC_BYTES = ANCHOR_HEVC.getBytes(StandardCharsets.UTF_8);
  private static final byte[] ANCHOR_HDR10_BYTES = ANCHOR_HDR10.getBytes(StandardCharsets.UTF_8);

  private static final int ACC_STATIC = 0x0008;
  private static final int ACC_NATIVE = 0x0100;
  private static final int ACC_ABSTRACT = 0x0400;

  public static final class Target {
    /** DEX descriptor of the concrete implementation class, e.g. {@code "Lo/kkM;"}. */
    public final String implDesc;
    /** DEX descriptor of the invoked owner (interface or impl), e.g. {@code "Lo/kkA;"}. */
    public final String invokedOwnerDesc;
    /** Obfuscated zero-arg {@code ()Z} method name, e.g. {@code "r"}. */
    public final String methodName;

    public Target(String implDesc, String invokedOwnerDesc, String methodName) {
      this.implDesc = implDesc;
      this.invokedOwnerDesc = invokedOwnerDesc;
      this.methodName = methodName;
    }

    /** Java class name for {@code ClassLoader.loadClass}, e.g. {@code "o.kkM"}. */
    public String implClassName() {
      if (implDesc.startsWith("L") && implDesc.endsWith(";")) {
        return implDesc.substring(1, implDesc.length() - 1).replace('/', '.');
      }
      return implDesc;
    }

    public String signature() {
      return implClassName() + "." + methodName + "()";
    }
  }

  public static final class Result {
    public final Target target;
    public final int dexScanned;
    public final int dexParsed;
    public final int implHits;
    public final int methodHits;
    public final boolean concreteVerified;

    Result(
        Target target,
        int dexScanned,
        int dexParsed,
        int implHits,
        int methodHits,
        boolean concreteVerified) {
      this.target = target;
      this.dexScanned = dexScanned;
      this.dexParsed = dexParsed;
      this.implHits = implHits;
      this.methodHits = methodHits;
      this.concreteVerified = concreteVerified;
    }
  }

  public static Result scanApk(File apk) throws IOException {
    if (apk == null || !apk.isFile()) return new Result(null, 0, 0, 0, 0, false);
    return scanDexBytes(DexReader.readApkDexBytes(apk));
  }

  public static Result scanDexBytes(List<byte[]> dexBytesList) {
    int dexScanned = 0;
    int dexParsed = 0;
    List<ImplCandidate> implCandidates = new ArrayList<>();
    List<InvokeCandidate> invokeCandidates = new ArrayList<>();

    for (byte[] raw : dexBytesList) {
      if (raw == null) continue;
      dexScanned++;
      boolean maybeImpl = DexReader.containsBytes(raw, ANCHOR_IMPL_BYTES);
      boolean maybeHevc =
          DexReader.containsBytes(raw, ANCHOR_HEVC_BYTES)
              && DexReader.containsBytes(raw, ANCHOR_HDR10_BYTES);
      if (!maybeImpl && !maybeHevc) continue;

      DexReader dex = DexReader.parse(raw);
      if (dex == null) continue;
      dexParsed++;

      if (maybeImpl) findImplCandidates(dex, implCandidates);
      if (maybeHevc) findHevcMethodCandidates(dex, invokeCandidates);
    }

    if (implCandidates.size() != 1) {
      return new Result(
          null, dexScanned, dexParsed, implCandidates.size(), invokeCandidates.size(), false);
    }

    ImplCandidate impl = implCandidates.get(0);
    Set<String> allowedOwners = new HashSet<>(impl.interfaces);
    allowedOwners.add(impl.ownerDesc);

    Map<String, String> methodToOwner = new LinkedHashMap<>();
    for (InvokeCandidate ic : invokeCandidates) {
      if (allowedOwners.contains(ic.ownerDesc)) {
        methodToOwner.putIfAbsent(ic.methodName, ic.ownerDesc);
      }
    }

    if (methodToOwner.size() != 1) {
      return new Result(null, dexScanned, dexParsed, 1, methodToOwner.size(), false);
    }

    Map.Entry<String, String> only = methodToOwner.entrySet().iterator().next();
    String methodName = only.getKey();
    String invokedOwner = only.getValue();
    boolean concrete = hasConcreteZeroArgBoolMethod(impl.dex, impl.classDataOff, methodName);
    if (!concrete) {
      return new Result(null, dexScanned, dexParsed, 1, 1, false);
    }
    return new Result(
        new Target(impl.ownerDesc, invokedOwner, methodName),
        dexScanned,
        dexParsed,
        1,
        1,
        true);
  }

  private static void findImplCandidates(DexReader dex, List<ImplCandidate> out) {
    int anchorSid = dex.findStringId(ANCHOR_IMPL);
    if (anchorSid < 0) return;
    int clinitNameSid = dex.findStringId("<clinit>");
    if (clinitNameSid < 0) return;

    dex.forEachClass(
        (classTypeIdx, accessFlags, interfacesOff, srcStrIdx, cdOff) -> {
          boolean[] matched = {false};
          dex.forEachMethod(
              cdOff,
              (mid, access, codeOff) -> {
                if (matched[0]) return;
                if (dex.methodNameIdx(mid) != clinitNameSid) return;
                dex.scanCode(
                    codeOff,
                    new DexReader.CodeVisitor() {
                      @Override
                      public void onString(int sid) {
                        if (sid == anchorSid) matched[0] = true;
                      }

                      @Override
                      public boolean stop() {
                        return matched[0];
                      }
                    });
              });
          if (matched[0]) {
            String ownerDesc = dex.typeAt(classTypeIdx);
            if (ownerDesc != null) {
              out.add(new ImplCandidate(dex, ownerDesc, dex.readInterfaces(interfacesOff), cdOff));
            }
          }
        });
  }

  private static void findHevcMethodCandidates(DexReader dex, List<InvokeCandidate> out) {
    int hevcSid = dex.findStringId(ANCHOR_HEVC);
    int hdr10Sid = dex.findStringId(ANCHOR_HDR10);
    int boolTid = dex.findTypeId("Z");
    if (hevcSid < 0 || hdr10Sid < 0 || boolTid < 0) return;

    dex.forEachClass(
        (classTypeIdx, accessFlags, interfacesOff, srcStrIdx, cdOff) ->
            dex.forEachMethod(
                cdOff,
                (mid, access, codeOff) -> {
                  boolean[] sawHdr10 = {false};
                  int[] lastZeroBoolMid = {-1};
                  List<Integer> matchedMids = new ArrayList<>();
                  dex.scanCode(
                      codeOff,
                      new DexReader.CodeVisitor() {
                        @Override
                        public void onString(int sid) {
                          if (sid == hdr10Sid) sawHdr10[0] = true;
                          if (sid == hevcSid && lastZeroBoolMid[0] >= 0) {
                            matchedMids.add(lastZeroBoolMid[0]);
                          }
                        }

                        @Override
                        public void onInvoke(int op, int invMid) {
                          if (dex.isZeroArgBoolMethod(invMid, boolTid)) {
                            lastZeroBoolMid[0] = invMid;
                          }
                        }
                      });
                  if (sawHdr10[0] && !matchedMids.isEmpty()) {
                    for (int invMid : matchedMids) {
                      String owner = dex.typeAt(dex.methodClassIdx(invMid));
                      String name = dex.stringAt(dex.methodNameIdx(invMid));
                      if (owner != null && name != null) {
                        out.add(new InvokeCandidate(owner, name));
                      }
                    }
                  }
                }));
  }

  private static boolean hasConcreteZeroArgBoolMethod(
      DexReader dex, int classDataOff, String methodName) {
    int nameSid = dex.findStringId(methodName);
    int boolTid = dex.findTypeId("Z");
    if (nameSid < 0 || boolTid < 0) return false;
    boolean[] found = {false};
    dex.forEachMethod(
        classDataOff,
        (mid, access, codeOff) -> {
          if (found[0]) return;
          if ((access & (ACC_STATIC | ACC_ABSTRACT | ACC_NATIVE)) != 0) return;
          if (dex.methodNameIdx(mid) != nameSid) return;
          if (dex.isZeroArgBoolMethod(mid, boolTid)) found[0] = true;
        });
    return found[0];
  }

  static boolean containsBytes(byte[] haystack, byte[] needle) {
    return DexReader.containsBytes(haystack, needle);
  }

  private static final class ImplCandidate {
    final DexReader dex;
    final String ownerDesc;
    final List<String> interfaces;
    final int classDataOff;

    ImplCandidate(DexReader dex, String ownerDesc, List<String> interfaces, int classDataOff) {
      this.dex = dex;
      this.ownerDesc = ownerDesc;
      this.interfaces = interfaces;
      this.classDataOff = classDataOff;
    }
  }

  private static final class InvokeCandidate {
    final String ownerDesc;
    final String methodName;

    InvokeCandidate(String ownerDesc, String methodName) {
      this.ownerDesc = ownerDesc;
      this.methodName = methodName;
    }
  }
}
