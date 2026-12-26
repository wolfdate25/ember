// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.themestore;

import dev.mokomis.oppopilot.core.DexReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Thin feature-local facade over {@link DexReader} for Theme Store structural anchor scanning.
 * Preserves the package-private visitor and {@link MethodRef} types used by {@code ThemeAnchors}.
 */
public final class ThemeDex {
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

    /** Java class name for {@code ClassLoader.loadClass} (e.g. {@code "xq.q"}). */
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

  interface ClassMethodVisitor {
    void onClass(int classTypeIdx, int accessFlags, int sourceFileStrIdx, int classDataOff);
  }

  interface EncodedMethodVisitor {
    void onMethod(int methodIdx, int accessFlags, int codeOff);
  }

  interface CodeVisitor {
    void onString(int stringIdx);

    void onInvoke(int methodIdx);
  }

  private final DexReader reader;

  private ThemeDex(DexReader reader) {
    this.reader = reader;
  }

  public static ThemeDex parse(byte[] dex) {
    DexReader r = DexReader.parse(dex);
    return r == null ? null : new ThemeDex(r);
  }

  public static boolean containsBytes(byte[] haystack, byte[] needle) {
    return DexReader.containsBytes(haystack, needle);
  }

  static byte[] utf8(String s) {
    return s.getBytes(StandardCharsets.UTF_8);
  }

  static byte[] dexLiteralBytes(String ascii) {
    return DexReader.dexLiteralBytes(ascii);
  }

  public String stringAt(int sid) {
    return reader.stringAt(sid);
  }

  public String typeAt(int tid) {
    return reader.typeAt(tid);
  }

  public int findStringId(String target) {
    return reader.findStringId(target);
  }

  public int findTypeId(String desc) {
    return reader.findTypeId(desc);
  }

  int methodClassIdx(int mid) {
    return reader.methodClassIdx(mid);
  }

  int methodProtoIdx(int mid) {
    return reader.methodProtoIdx(mid);
  }

  int methodNameIdx(int mid) {
    return reader.methodNameIdx(mid);
  }

  int protoRetTypeIdx(int pid) {
    return reader.protoRetTypeIdx(pid);
  }

  int protoParamCount(int pid) {
    return reader.protoParamCount(pid);
  }

  int protoParamTypeIdx(int pid, int index) {
    return reader.protoParamTypeIdx(pid, index);
  }

  boolean protoMatches(int pid, int[] expectedParamTypeIds, int expectedRetTypeId) {
    return reader.protoMatches(pid, expectedParamTypeIds, expectedRetTypeId);
  }

  public MethodRef methodRef(int mid) {
    DexReader.MethodRef ref = reader.methodRef(mid);
    return ref == null ? null : new MethodRef(ref.owner, ref.name, ref.params, ref.ret);
  }

  public int findMethodId(String ownerDesc, String name, String[] paramDescs, String retDesc) {
    return reader.findMethodId(ownerDesc, name, paramDescs, retDesc);
  }

  public int[] findMethodIdsByOwnerAndProto(
      String ownerDesc, String[] paramDescs, String retDesc) {
    return reader.findMethodIdsByOwnerAndProto(ownerDesc, paramDescs, retDesc);
  }

  void forEachClass(ClassMethodVisitor visitor) {
    reader.forEachClass(
        (classTypeIdx, accessFlags, interfacesOff, sourceFileStrIdx, classDataOff) ->
            visitor.onClass(classTypeIdx, accessFlags, sourceFileStrIdx, classDataOff));
  }

  void forEachMethod(int classDataOff, EncodedMethodVisitor visitor) {
    reader.forEachMethod(classDataOff, visitor::onMethod);
  }

  void scanCode(int codeOff, CodeVisitor visitor) {
    reader.scanCode(
        codeOff,
        new DexReader.CodeVisitor() {
          @Override
          public void onString(int stringIdx) {
            visitor.onString(stringIdx);
          }

          @Override
          public void onInvoke(int op, int methodIdx) {
            visitor.onInvoke(methodIdx);
          }
        });
  }
}
