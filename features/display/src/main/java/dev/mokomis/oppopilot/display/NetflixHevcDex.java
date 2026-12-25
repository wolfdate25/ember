// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.display;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Pure-Java read-only DEX structural resolver for Netflix's obfuscated HEVC enablement gate.
 *
 * <p>On OPD2515 (and other AV1-capable Android devices), Netflix's hardware codec check passes for
 * {@code c2.qti.hevc.decoder.secure} (Main10 &amp; HDR10 High Level 6), yet {@code
 * ConfiguredDeviceCapabilitiesImpl}'s {@code isHevcEnabled()} gate can return {@code false}, hiding
 * HEVC from Supported Hardware Codecs and omitting {@code hevc-main10-*} profiles.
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

  private static final int[] OP_LEN = new int[256];

  static {
    Arrays.fill(OP_LEN, 1);
    int[] len2 = {
      0x02, 0x05, 0x08, 0x13, 0x15, 0x16, 0x19, 0x1a, 0x1c, 0x1f, 0x20, 0x22, 0x23, 0x29, 0xfe, 0xff
    };
    for (int op : len2) OP_LEN[op] = 2;
    for (int op = 0x2d; op <= 0x3d; op++) OP_LEN[op] = 2;
    for (int op = 0x44; op <= 0x6d; op++) OP_LEN[op] = 2;
    for (int op = 0x90; op <= 0xaf; op++) OP_LEN[op] = 2;
    for (int op = 0xd0; op <= 0xe2; op++) OP_LEN[op] = 2;
    int[] len3 = {
      0x03, 0x06, 0x09, 0x14, 0x17, 0x1b, 0x24, 0x25, 0x26, 0x2a, 0x2b, 0x2c, 0xfc, 0xfd
    };
    for (int op : len3) OP_LEN[op] = 3;
    for (int op = 0x6e; op <= 0x72; op++) OP_LEN[op] = 3;
    for (int op = 0x74; op <= 0x78; op++) OP_LEN[op] = 3;
    OP_LEN[0xfa] = 4;
    OP_LEN[0xfb] = 4;
    OP_LEN[0x18] = 5;
  }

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
    List<byte[]> dexList = new ArrayList<>();
    try (ZipFile zip = new ZipFile(apk)) {
      Enumeration<? extends ZipEntry> entries = zip.entries();
      while (entries.hasMoreElements()) {
        ZipEntry e = entries.nextElement();
        String name = e.getName();
        if (name.startsWith("classes") && name.endsWith(".dex") && !name.contains("/")) {
          dexList.add(readAll(zip.getInputStream(e)));
        }
      }
    }
    return scanDexBytes(dexList);
  }

  public static Result scanDexBytes(List<byte[]> dexBytesList) {
    int dexScanned = 0;
    int dexParsed = 0;
    List<ImplCandidate> implCandidates = new ArrayList<>();
    List<InvokeCandidate> invokeCandidates = new ArrayList<>();

    for (byte[] raw : dexBytesList) {
      if (raw == null) continue;
      dexScanned++;
      boolean maybeImpl = containsBytes(raw, ANCHOR_IMPL_BYTES);
      boolean maybeHevc =
          containsBytes(raw, ANCHOR_HEVC_BYTES) && containsBytes(raw, ANCHOR_HDR10_BYTES);
      if (!maybeImpl && !maybeHevc) continue;

      Dex dex = Dex.parse(raw);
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

  private static void findImplCandidates(Dex dex, List<ImplCandidate> out) {
    int anchorSid = dex.findStringId(ANCHOR_IMPL);
    if (anchorSid < 0) return;
    int clinitNameSid = dex.findStringId("<clinit>");
    if (clinitNameSid < 0) return;

    for (int ci = 0; ci < dex.clsSize; ci++) {
      int base = dex.clsOff + ci * 32;
      int classTypeIdx = dex.bb.getInt(base);
      int interfacesOff = dex.bb.getInt(base + 12);
      int cdOff = dex.bb.getInt(base + 24);
      if (cdOff == 0) continue;

      boolean[] matched = {false};
      dex.forEachMethod(
          cdOff,
          (mid, access, codeOff) -> {
            if (matched[0]) return;
            if (dex.methodNameIdx(mid) != clinitNameSid) return;
            dex.scanCode(
                codeOff,
                (sid) -> {
                  if (sid == anchorSid) matched[0] = true;
                },
                null);
          });
      if (matched[0]) {
        String ownerDesc = dex.typeAt(classTypeIdx);
        if (ownerDesc != null) {
          out.add(new ImplCandidate(dex, ownerDesc, dex.readInterfaces(interfacesOff), cdOff));
        }
      }
    }
  }

  private static void findHevcMethodCandidates(Dex dex, List<InvokeCandidate> out) {
    int hevcSid = dex.findStringId(ANCHOR_HEVC);
    int hdr10Sid = dex.findStringId(ANCHOR_HDR10);
    int boolTid = dex.findTypeId("Z");
    if (hevcSid < 0 || hdr10Sid < 0 || boolTid < 0) return;

    for (int ci = 0; ci < dex.clsSize; ci++) {
      int cdOff = dex.bb.getInt(dex.clsOff + ci * 32 + 24);
      if (cdOff == 0) continue;
      dex.forEachMethod(
          cdOff,
          (mid, access, codeOff) -> {
            boolean[] sawHdr10 = {false};
            int[] lastZeroBoolMid = {-1};
            List<Integer> matchedMids = new ArrayList<>();
            dex.scanCode(
                codeOff,
                (sid) -> {
                  if (sid == hdr10Sid) sawHdr10[0] = true;
                  if (sid == hevcSid && lastZeroBoolMid[0] >= 0) {
                    matchedMids.add(lastZeroBoolMid[0]);
                  }
                },
                (invMid) -> {
                  if (dex.isZeroArgBoolMethod(invMid, boolTid)) {
                    lastZeroBoolMid[0] = invMid;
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
          });
    }
  }

  private static boolean hasConcreteZeroArgBoolMethod(
      Dex dex, int classDataOff, String methodName) {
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

  private static byte[] readAll(InputStream in) throws IOException {
    try (InputStream is = in;
        ByteArrayOutputStream out = new ByteArrayOutputStream()) {
      byte[] buf = new byte[16384];
      int n;
      while ((n = is.read(buf)) >= 0) out.write(buf, 0, n);
      return out.toByteArray();
    }
  }

  static boolean containsBytes(byte[] haystack, byte[] needle) {
    if (haystack == null || needle == null || needle.length == 0 || needle.length > haystack.length) {
      return false;
    }
    byte first = needle[0];
    int max = haystack.length - needle.length;
    outer:
    for (int i = 0; i <= max; i++) {
      if (haystack[i] != first) {
        while (++i <= max && haystack[i] != first) {}
      }
      if (i <= max) {
        for (int j = 1; j < needle.length; j++) {
          if (haystack[i + j] != needle[j]) continue outer;
        }
        return true;
      }
    }
    return false;
  }

  private static final class ImplCandidate {
    final Dex dex;
    final String ownerDesc;
    final List<String> interfaces;
    final int classDataOff;

    ImplCandidate(Dex dex, String ownerDesc, List<String> interfaces, int classDataOff) {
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

  private interface EncodedMethodVisitor {
    void onMethod(int methodIdx, int accessFlags, int codeOff);
  }

  private interface IntVisitor {
    void accept(int value);
  }

  private static final class Dex {
    final byte[] dex;
    final ByteBuffer bb;
    final int strSize, strOff;
    final int typeSize, typeOff;
    final int protoSize, protoOff;
    final int methSize, methOff;
    final int clsSize, clsOff;
    private final String[] stringCache;

    private Dex(
        byte[] dex,
        ByteBuffer bb,
        int strSize,
        int strOff,
        int typeSize,
        int typeOff,
        int protoSize,
        int protoOff,
        int methSize,
        int methOff,
        int clsSize,
        int clsOff) {
      this.dex = dex;
      this.bb = bb;
      this.strSize = strSize;
      this.strOff = strOff;
      this.typeSize = typeSize;
      this.typeOff = typeOff;
      this.protoSize = protoSize;
      this.protoOff = protoOff;
      this.methSize = methSize;
      this.methOff = methOff;
      this.clsSize = clsSize;
      this.clsOff = clsOff;
      this.stringCache = new String[strSize];
    }

    static Dex parse(byte[] dex) {
      if (dex == null || dex.length < 112) return null;
      if (dex[0] != 'd' || dex[1] != 'e' || dex[2] != 'x' || dex[3] != '\n') return null;
      ByteBuffer bb = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN);
      int strSize = bb.getInt(56), strOff = bb.getInt(60);
      int typeSize = bb.getInt(64), typeOff = bb.getInt(68);
      int protoSize = bb.getInt(72), protoOff = bb.getInt(76);
      int methSize = bb.getInt(88), methOff = bb.getInt(92);
      int clsSize = bb.getInt(96), clsOff = bb.getInt(100);
      if (!validTable(dex.length, strSize, strOff, 4)
          || !validTable(dex.length, typeSize, typeOff, 4)
          || !validTable(dex.length, protoSize, protoOff, 12)
          || !validTable(dex.length, methSize, methOff, 8)
          || !validTable(dex.length, clsSize, clsOff, 32)) {
        return null;
      }
      return new Dex(
          dex, bb, strSize, strOff, typeSize, typeOff, protoSize, protoOff, methSize, methOff,
          clsSize, clsOff);
    }

    private static boolean validTable(int len, int size, int off, int elemBytes) {
      if (size < 0) return false;
      if (size == 0) return true;
      if (off < 0) return false;
      return (long) off + (long) size * elemBytes <= len;
    }

    String stringAt(int sid) {
      if (sid < 0 || sid >= strSize) return null;
      String cached = stringCache[sid];
      if (cached != null) return cached;
      int off = bb.getInt(strOff + sid * 4);
      if (off < 0 || off >= dex.length) return null;
      String decoded = decodeMutf8(dex, off);
      stringCache[sid] = decoded;
      return decoded;
    }

    String typeAt(int tid) {
      if (tid < 0 || tid >= typeSize) return null;
      return stringAt(bb.getInt(typeOff + tid * 4));
    }

    int findStringId(String target) {
      int lo = 0, hi = strSize - 1;
      while (lo <= hi) {
        int mid = (lo + hi) >>> 1;
        String s = stringAt(mid);
        if (s == null) return -1;
        int cmp = s.compareTo(target);
        if (cmp < 0) lo = mid + 1;
        else if (cmp > 0) hi = mid - 1;
        else return mid;
      }
      return -1;
    }

    int findTypeId(String desc) {
      int sid = findStringId(desc);
      if (sid < 0) return -1;
      int lo = 0, hi = typeSize - 1;
      while (lo <= hi) {
        int mid = (lo + hi) >>> 1;
        int dIdx = bb.getInt(typeOff + mid * 4);
        if (dIdx < sid) lo = mid + 1;
        else if (dIdx > sid) hi = mid - 1;
        else return mid;
      }
      return -1;
    }

    int methodClassIdx(int mid) {
      return bb.getShort(methOff + mid * 8) & 0xffff;
    }

    int methodProtoIdx(int mid) {
      return bb.getShort(methOff + mid * 8 + 2) & 0xffff;
    }

    int methodNameIdx(int mid) {
      return bb.getInt(methOff + mid * 8 + 4);
    }

    boolean isZeroArgBoolMethod(int mid, int boolTid) {
      if (mid < 0 || mid >= methSize) return false;
      int pid = methodProtoIdx(mid);
      if (pid < 0 || pid >= protoSize) return false;
      if (bb.getInt(protoOff + pid * 12 + 4) != boolTid) return false;
      int pOff = bb.getInt(protoOff + pid * 12 + 8);
      if (pOff == 0) return true;
      if (pOff < 0 || pOff + 4 > dex.length) return false;
      return bb.getInt(pOff) == 0;
    }

    List<String> readInterfaces(int ifOff) {
      if (ifOff <= 0 || ifOff + 4 > dex.length) return Collections.emptyList();
      int count = bb.getInt(ifOff);
      if (count <= 0 || (long) ifOff + 4 + (long) count * 2 > dex.length) {
        return Collections.emptyList();
      }
      List<String> out = new ArrayList<>(count);
      for (int i = 0; i < count; i++) {
        String t = typeAt(bb.getShort(ifOff + 4 + i * 2) & 0xffff);
        if (t != null) out.add(t);
      }
      return out;
    }

    void forEachMethod(int classDataOff, EncodedMethodVisitor visitor) {
      if (classDataOff <= 0 || classDataOff >= dex.length) return;
      int[] off = {classDataOff};
      int sfCnt = uleb(dex, off);
      int ifCnt = uleb(dex, off);
      int dmCnt = uleb(dex, off);
      int vmCnt = uleb(dex, off);
      if (sfCnt < 0 || ifCnt < 0 || dmCnt < 0 || vmCnt < 0) return;
      for (int k = 0; k < sfCnt + ifCnt; k++) {
        if (uleb(dex, off) < 0 || uleb(dex, off) < 0) return;
      }
      for (int pass = 0; pass < 2; pass++) {
        int count = pass == 0 ? dmCnt : vmCnt;
        int mid = 0;
        for (int k = 0; k < count; k++) {
          int delta = uleb(dex, off);
          int access = uleb(dex, off);
          int codeOff = uleb(dex, off);
          if (delta < 0 || access < 0 || codeOff < 0) return;
          mid += delta;
          if (codeOff != 0 && mid >= 0 && mid < methSize) {
            visitor.onMethod(mid, access, codeOff);
          }
        }
      }
    }

    void scanCode(int codeOff, IntVisitor onString, IntVisitor onInvoke) {
      if (codeOff <= 0 || codeOff + 16 > dex.length) return;
      int insnsSize = bb.getInt(codeOff + 12);
      if (insnsSize <= 0) return;
      int base = codeOff + 16;
      if ((long) base + (long) insnsSize * 2 > dex.length) return;
      int i = 0;
      while (i < insnsSize) {
        int u = bb.getShort(base + i * 2) & 0xffff;
        if (u == 0x0100) {
          if (i + 2 > insnsSize) break;
          int sz = bb.getShort(base + (i + 1) * 2) & 0xffff;
          long step = (long) sz * 2L + 4L;
          if (step <= 0 || i + step > insnsSize) break;
          i += (int) step;
          continue;
        } else if (u == 0x0200) {
          if (i + 2 > insnsSize) break;
          int sz = bb.getShort(base + (i + 1) * 2) & 0xffff;
          long step = (long) sz * 4L + 2L;
          if (step <= 0 || i + step > insnsSize) break;
          i += (int) step;
          continue;
        } else if (u == 0x0300) {
          if (i + 4 > insnsSize) break;
          int ew = bb.getShort(base + (i + 1) * 2) & 0xffff;
          int cnt = bb.getInt(base + (i + 2) * 2);
          if (cnt < 0) break;
          long step = ((long) cnt * (long) ew + 1L) / 2L + 4L;
          if (step <= 0 || i + step > insnsSize) break;
          i += (int) step;
          continue;
        }
        int op = u & 0xff;
        int len = OP_LEN[op];
        if (i + len > insnsSize) break;
        if (onString != null) {
          if (op == 0x1a) {
            onString.accept(bb.getShort(base + (i + 1) * 2) & 0xffff);
          } else if (op == 0x1b) {
            onString.accept(bb.getInt(base + (i + 1) * 2));
          }
        }
        if (onInvoke != null && ((op >= 0x6e && op <= 0x72) || (op >= 0x74 && op <= 0x78))) {
          onInvoke.accept(bb.getShort(base + (i + 1) * 2) & 0xffff);
        }
        i += len;
      }
    }

    private static int uleb(byte[] buf, int[] pos) {
      int res = 0, shift = 0, p = pos[0];
      while (p < buf.length && shift < 35) {
        int b = buf[p++] & 0xff;
        res |= (b & 0x7f) << shift;
        if ((b & 0x80) == 0) {
          pos[0] = p;
          return res;
        }
        shift += 7;
      }
      pos[0] = p;
      return -1;
    }

    private static String decodeMutf8(byte[] buf, int off) {
      int[] pos = {off};
      int utf16Len = uleb(buf, pos);
      if (utf16Len < 0) return "";
      int p = pos[0];
      char[] chars = new char[utf16Len];
      int out = 0;
      while (p < buf.length) {
        int a = buf[p++] & 0xff;
        if (a == 0) break;
        char c;
        if (a < 0x80) {
          c = (char) a;
        } else if ((a & 0xe0) == 0xc0) {
          if (p >= buf.length) break;
          int b = buf[p++] & 0xff;
          c = (char) (((a & 0x1f) << 6) | (b & 0x3f));
        } else if ((a & 0xf0) == 0xe0) {
          if (p + 1 >= buf.length) break;
          int b = buf[p++] & 0xff;
          int d = buf[p++] & 0xff;
          c = (char) (((a & 0x0f) << 12) | ((b & 0x3f) << 6) | (d & 0x3f));
        } else {
          c = '\ufffd';
        }
        if (out >= chars.length) {
          chars = Arrays.copyOf(chars, Math.max(chars.length * 2, out + 16));
        }
        chars[out++] = c;
      }
      return new String(chars, 0, out);
    }
  }
}
