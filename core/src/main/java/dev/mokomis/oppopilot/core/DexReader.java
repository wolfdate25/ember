// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.core;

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
 * Pure-Java, bounds-checked read-only DEX parser shared by all structural anchor scanners
 * (Launcher, Netflix HEVC, Theme Store). Uses binary search over the sorted {@code string_ids},
 * {@code type_ids}, and {@code method_ids} tables and lazily caches decoded strings.
 */
public final class DexReader {
  public static final int[] OP_LEN = new int[256];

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
    OP_LEN[0xfa] = 4; // invoke-polymorphic (45cc)
    OP_LEN[0xfb] = 4; // invoke-polymorphic/range (4rcc)
    OP_LEN[0x18] = 5; // const-wide (51l)
  }

  public static final class MethodRef {
    public final String owner;
    public final String name;
    public final String[] params;
    public final String ret;
    private final int hash;

    public MethodRef(String owner, String name, String[] params, String ret) {
      this.owner = owner;
      this.name = name;
      this.params = params.clone();
      this.ret = ret;
      this.hash = Objects.hash(owner, name, ret, Arrays.hashCode(this.params));
    }

    public String className() {
      if (owner.startsWith("L") && owner.endsWith(";")) {
        return owner.substring(1, owner.length() - 1).replace('/', '.');
      }
      return owner;
    }

    public String signature() {
      StringBuilder sb = new StringBuilder();
      sb.append(owner).append("->").append(name).append('(');
      for (String p : params) sb.append(p);
      sb.append(')').append(ret);
      return sb.toString();
    }

    @Override
    public int hashCode() {
      return hash;
    }

    @Override
    public boolean equals(Object o) {
      if (this == o) return true;
      if (!(o instanceof MethodRef)) return false;
      MethodRef m = (MethodRef) o;
      return owner.equals(m.owner)
          && name.equals(m.name)
          && ret.equals(m.ret)
          && Arrays.equals(params, m.params);
    }

    @Override
    public String toString() {
      return signature();
    }
  }

  public static final class FieldRef {
    public final String owner;
    public final String name;
    private final int hash;

    public FieldRef(String owner, String name) {
      this.owner = owner;
      this.name = name;
      this.hash = Objects.hash(owner, name);
    }

    @Override
    public int hashCode() {
      return hash;
    }

    @Override
    public boolean equals(Object o) {
      if (this == o) return true;
      if (!(o instanceof FieldRef)) return false;
      FieldRef f = (FieldRef) o;
      return owner.equals(f.owner) && name.equals(f.name);
    }
  }

  public interface ClassVisitor {
    void onClass(int classTypeIdx, int accessFlags, int interfacesOff, int sourceFileStrIdx, int classDataOff);
  }

  public interface EncodedMethodVisitor {
    void onMethod(int methodIdx, int accessFlags, int codeOff);
  }

  public interface CodeVisitor {
    default void onString(int stringIdx) {}

    default void onInvoke(int op, int methodIdx) {}

    default void onSget(int fieldIdx) {}

    default boolean stop() {
      return false;
    }
  }

  public final byte[] dex;
  public final ByteBuffer bb;
  public final int strSize, strOff;
  public final int typeSize, typeOff;
  public final int protoSize, protoOff;
  public final int fieldSize, fieldOff;
  public final int methSize, methOff;
  public final int clsSize, clsOff;
  private final String[] stringCache;

  private DexReader(
      byte[] dex,
      ByteBuffer bb,
      int strSize,
      int strOff,
      int typeSize,
      int typeOff,
      int protoSize,
      int protoOff,
      int fieldSize,
      int fieldOff,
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
    this.fieldSize = fieldSize;
    this.fieldOff = fieldOff;
    this.methSize = methSize;
    this.methOff = methOff;
    this.clsSize = clsSize;
    this.clsOff = clsOff;
    this.stringCache = new String[strSize];
  }

  /** Parses the DEX header after validating magic and all table bounds; returns null if malformed. */
  public static DexReader parse(byte[] dex) {
    if (dex == null || dex.length < 112) return null;
    if (dex[0] != 'd' || dex[1] != 'e' || dex[2] != 'x' || dex[3] != '\n') return null;
    ByteBuffer bb = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN);
    int strSize = bb.getInt(56), strOff = bb.getInt(60);
    int typeSize = bb.getInt(64), typeOff = bb.getInt(68);
    int protoSize = bb.getInt(72), protoOff = bb.getInt(76);
    int fieldSize = bb.getInt(80), fieldOff = bb.getInt(84);
    int methSize = bb.getInt(88), methOff = bb.getInt(92);
    int clsSize = bb.getInt(96), clsOff = bb.getInt(100);
    if (!validTable(dex.length, strSize, strOff, 4)
        || !validTable(dex.length, typeSize, typeOff, 4)
        || !validTable(dex.length, protoSize, protoOff, 12)
        || !validTable(dex.length, fieldSize, fieldOff, 8)
        || !validTable(dex.length, methSize, methOff, 8)
        || !validTable(dex.length, clsSize, clsOff, 32)) {
      return null;
    }
    return new DexReader(
        dex, bb, strSize, strOff, typeSize, typeOff, protoSize, protoOff, fieldSize, fieldOff,
        methSize, methOff, clsSize, clsOff);
  }

  /** Reads all top-level {@code classes*.dex} entries from an APK file. */
  public static List<byte[]> readApkDexBytes(File apk) throws IOException {
    List<byte[]> out = new ArrayList<>();
    if (apk == null || !apk.isFile()) return out;
    try (ZipFile zip = new ZipFile(apk)) {
      Enumeration<? extends ZipEntry> entries = zip.entries();
      while (entries.hasMoreElements()) {
        ZipEntry e = entries.nextElement();
        String name = e.getName();
        if (name.startsWith("classes") && name.endsWith(".dex") && !name.contains("/")) {
          out.add(readAll(zip.getInputStream(e)));
        }
      }
    }
    return out;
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

  public static boolean validTable(int len, int size, int off, int elemBytes) {
    if (size < 0) return false;
    if (size == 0) return true;
    if (off < 0) return false;
    return (long) off + (long) size * elemBytes <= len;
  }

  /** Fast raw byte scan used to skip DEX files that cannot contain an anchor string. */
  public static boolean containsBytes(byte[] haystack, byte[] needle) {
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

  /** MUTF-8 DEX string entry for a short ASCII literal: {@code [len][bytes...][0]}. */
  public static byte[] dexLiteralBytes(String ascii) {
    byte[] raw = ascii.getBytes(StandardCharsets.UTF_8);
    if (raw.length >= 128) return raw;
    byte[] out = new byte[raw.length + 2];
    out[0] = (byte) raw.length;
    System.arraycopy(raw, 0, out, 1, raw.length);
    out[out.length - 1] = 0;
    return out;
  }

  public String stringAt(int sid) {
    if (sid < 0 || sid >= strSize) return null;
    String cached = stringCache[sid];
    if (cached != null) return cached;
    int off = bb.getInt(strOff + sid * 4);
    if (off < 0 || off >= dex.length) return null;
    String decoded = decodeMutf8(dex, off);
    stringCache[sid] = decoded;
    return decoded;
  }

  public String typeAt(int tid) {
    if (tid < 0 || tid >= typeSize) return null;
    return stringAt(bb.getInt(typeOff + tid * 4));
  }

  /** Binary search on sorted {@code string_ids} (UTF-16 code-unit order per DEX spec). */
  public int findStringId(String target) {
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

  /** Binary search on sorted {@code type_ids} (sorted ascending by {@code descriptor_idx}). */
  public int findTypeId(String desc) {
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

  public int methodClassIdx(int mid) {
    return bb.getShort(methOff + mid * 8) & 0xffff;
  }

  public int methodProtoIdx(int mid) {
    return bb.getShort(methOff + mid * 8 + 2) & 0xffff;
  }

  public int methodNameIdx(int mid) {
    return bb.getInt(methOff + mid * 8 + 4);
  }

  public int fieldClassIdx(int fid) {
    return bb.getShort(fieldOff + fid * 8) & 0xffff;
  }

  public int fieldNameIdx(int fid) {
    return bb.getInt(fieldOff + fid * 8 + 4);
  }

  public int protoRetTypeIdx(int pid) {
    return bb.getInt(protoOff + pid * 12 + 4);
  }

  public int protoParamCount(int pid) {
    int pOff = bb.getInt(protoOff + pid * 12 + 8);
    if (pOff == 0) return 0;
    if (pOff < 0 || pOff + 4 > dex.length) return -1;
    return bb.getInt(pOff);
  }

  public int protoParamTypeIdx(int pid, int index) {
    int pOff = bb.getInt(protoOff + pid * 12 + 8);
    return bb.getShort(pOff + 4 + index * 2) & 0xffff;
  }

  public boolean protoMatches(int pid, int[] expectedParamTypeIds, int expectedRetTypeId) {
    if (pid < 0 || pid >= protoSize) return false;
    if (protoRetTypeIdx(pid) != expectedRetTypeId) return false;
    int cnt = protoParamCount(pid);
    if (cnt != expectedParamTypeIds.length) return false;
    int pOff = bb.getInt(protoOff + pid * 12 + 8);
    if (cnt > 0 && (long) pOff + 4 + (long) cnt * 2 > dex.length) return false;
    for (int k = 0; k < cnt; k++) {
      if ((bb.getShort(pOff + 4 + k * 2) & 0xffff) != expectedParamTypeIds[k]) return false;
    }
    return true;
  }

  public boolean isZeroArgBoolMethod(int mid, int boolTid) {
    if (mid < 0 || mid >= methSize) return false;
    int pid = methodProtoIdx(mid);
    if (pid < 0 || pid >= protoSize) return false;
    if (protoRetTypeIdx(pid) != boolTid) return false;
    return protoParamCount(pid) == 0;
  }

  public MethodRef methodRef(int mid) {
    if (mid < 0 || mid >= methSize) return null;
    int cIdx = methodClassIdx(mid);
    int pIdx = methodProtoIdx(mid);
    int nIdx = methodNameIdx(mid);
    String owner = typeAt(cIdx);
    String name = stringAt(nIdx);
    String ret = typeAt(protoRetTypeIdx(pIdx));
    int cnt = protoParamCount(pIdx);
    if (owner == null || name == null || ret == null || cnt < 0) return null;
    String[] params = new String[cnt];
    int pOff = bb.getInt(protoOff + pIdx * 12 + 8);
    if (cnt > 0 && (long) pOff + 4 + (long) cnt * 2 > dex.length) return null;
    for (int k = 0; k < cnt; k++) {
      params[k] = typeAt(bb.getShort(pOff + 4 + k * 2) & 0xffff);
      if (params[k] == null) return null;
    }
    return new MethodRef(owner, name, params, ret);
  }

  public FieldRef fieldRef(int fid) {
    if (fid < 0 || fid >= fieldSize) return null;
    String owner = typeAt(fieldClassIdx(fid));
    String name = stringAt(fieldNameIdx(fid));
    return (owner == null || name == null) ? null : new FieldRef(owner, name);
  }

  /** Finds an exact method ID in sorted {@code method_ids}, or -1 if absent. */
  public int findMethodId(String ownerDesc, String name, String[] paramDescs, String retDesc) {
    int cIdx = findTypeId(ownerDesc);
    int nIdx = findStringId(name);
    int retIdx = findTypeId(retDesc);
    if (cIdx < 0 || nIdx < 0 || retIdx < 0) return -1;
    int[] paramIds = new int[paramDescs.length];
    for (int i = 0; i < paramDescs.length; i++) {
      paramIds[i] = findTypeId(paramDescs[i]);
      if (paramIds[i] < 0) return -1;
    }
    int pos = lowerBoundMethodByClassAndName(cIdx, nIdx);
    for (int i = pos; i < methSize; i++) {
      if (methodClassIdx(i) != cIdx || methodNameIdx(i) != nIdx) break;
      if (protoMatches(methodProtoIdx(i), paramIds, retIdx)) return i;
    }
    return -1;
  }

  /** Finds all method IDs on {@code ownerDesc} matching the given prototype (any method name). */
  public int[] findMethodIdsByOwnerAndProto(
      String ownerDesc, String[] paramDescs, String retDesc) {
    int cIdx = findTypeId(ownerDesc);
    int retIdx = findTypeId(retDesc);
    if (cIdx < 0 || retIdx < 0) return new int[0];
    int[] paramIds = new int[paramDescs.length];
    for (int i = 0; i < paramDescs.length; i++) {
      paramIds[i] = findTypeId(paramDescs[i]);
      if (paramIds[i] < 0) return new int[0];
    }
    int pos = lowerBoundMethodByClass(cIdx);
    int count = 0;
    for (int i = pos; i < methSize && methodClassIdx(i) == cIdx; i++) {
      if (protoMatches(methodProtoIdx(i), paramIds, retIdx)) count++;
    }
    if (count == 0) return new int[0];
    int[] out = new int[count];
    int idx = 0;
    for (int i = pos; i < methSize && methodClassIdx(i) == cIdx; i++) {
      if (protoMatches(methodProtoIdx(i), paramIds, retIdx)) out[idx++] = i;
    }
    return out;
  }

  private int lowerBoundMethodByClass(int cIdx) {
    int lo = 0, hi = methSize;
    while (lo < hi) {
      int mid = (lo + hi) >>> 1;
      if (methodClassIdx(mid) < cIdx) lo = mid + 1;
      else hi = mid;
    }
    return lo;
  }

  private int lowerBoundMethodByClassAndName(int cIdx, int nIdx) {
    int lo = 0, hi = methSize;
    while (lo < hi) {
      int mid = (lo + hi) >>> 1;
      int mc = methodClassIdx(mid);
      if (mc < cIdx || (mc == cIdx && methodNameIdx(mid) < nIdx)) lo = mid + 1;
      else hi = mid;
    }
    return lo;
  }

  public List<String> readInterfaces(int ifOff) {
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

  public void forEachClass(ClassVisitor visitor) {
    for (int ci = 0; ci < clsSize; ci++) {
      int base = clsOff + ci * 32;
      int classTypeIdx = bb.getInt(base);
      int access = bb.getInt(base + 4);
      int interfacesOff = bb.getInt(base + 12);
      int srcStrIdx = bb.getInt(base + 16);
      int cdOff = bb.getInt(base + 24);
      if (cdOff == 0) continue;
      visitor.onClass(classTypeIdx, access, interfacesOff, srcStrIdx, cdOff);
    }
  }

  public void forEachMethod(int classDataOff, EncodedMethodVisitor visitor) {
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

  public void scanCode(int codeOff, CodeVisitor visitor) {
    if (codeOff <= 0 || codeOff + 16 > dex.length) return;
    int insnsSize = bb.getInt(codeOff + 12);
    if (insnsSize <= 0) return;
    int base = codeOff + 16;
    if ((long) base + (long) insnsSize * 2L > dex.length) return;
    int i = 0;
    while (i < insnsSize && !visitor.stop()) {
      int u = bb.getShort(base + i * 2) & 0xffff;
      int pStep = payloadStep(bb, base, i, insnsSize, u);
      if (pStep < 0) break;
      if (pStep > 0) {
        i += pStep;
        continue;
      }
      int op = u & 0xff;
      int len = OP_LEN[op];
      if (i + len > insnsSize) break;
      if (op == 0x1a) {
        visitor.onString(bb.getShort(base + (i + 1) * 2) & 0xffff);
      } else if (op == 0x1b) {
        visitor.onString(bb.getInt(base + (i + 1) * 2));
      } else if ((op >= 0x6e && op <= 0x72) || (op >= 0x74 && op <= 0x78)) {
        visitor.onInvoke(op, bb.getShort(base + (i + 1) * 2) & 0xffff);
      } else if (op >= 0x60 && op <= 0x66) {
        visitor.onSget(bb.getShort(base + (i + 1) * 2) & 0xffff);
      }
      i += len;
    }
  }

  private static int payloadStep(ByteBuffer bb, int base, int i, int insnsSize, int u) {
    if (u == 0x0100) {
      if (i + 2 > insnsSize) return -1;
      int sz = bb.getShort(base + (i + 1) * 2) & 0xffff;
      long step = (long) sz * 2L + 4L;
      return (step <= 0 || i + step > insnsSize) ? -1 : (int) step;
    }
    if (u == 0x0200) {
      if (i + 2 > insnsSize) return -1;
      int sz = bb.getShort(base + (i + 1) * 2) & 0xffff;
      long step = (long) sz * 4L + 2L;
      return (step <= 0 || i + step > insnsSize) ? -1 : (int) step;
    }
    if (u == 0x0300) {
      if (i + 4 > insnsSize) return -1;
      int ew = bb.getShort(base + (i + 1) * 2) & 0xffff;
      int cnt = bb.getInt(base + (i + 2) * 2);
      if (cnt < 0) return -1;
      long step = ((long) cnt * (long) ew + 1L) / 2L + 4L;
      return (step <= 0 || i + step > insnsSize) ? -1 : (int) step;
    }
    return 0;
  }

  public static int uleb(byte[] buf, int[] pos) {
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

  public static String decodeMutf8(byte[] buf, int off) {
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
