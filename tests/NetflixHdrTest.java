package dev.mokomis.oppopilot.display;

import dev.mokomis.oppopilot.core.*;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.*;

public final class NetflixHdrTest {
  public static void main(String[] args) throws Exception {
    // 1. Validation: unknown or shell-injecting preset IDs must fail before touching root.
    NetflixHdrRepository neverRoot =
        new NetflixHdrRepository(
            new RootExecutor(
                () -> {
                  throw new AssertionError("root must not run for invalid preset");
                }));
    for (String bad : new String[] {null, "", "OPPO", "oppo_find_n3; reboot", "../evil", "pixel"}) {
      try {
        neverRoot.setPreset(bad);
        throw new AssertionError("accepted invalid preset: " + bad);
      } catch (IllegalArgumentException expected) {
      }
    }
    if (NetflixHdrSettings.profileFor(null) != null
        || NetflixHdrSettings.profileFor("") != null
        || NetflixHdrSettings.profileFor("unknown_model") != null
        || NetflixHdrSettings.profileFor("off") != null) {
      throw new AssertionError("invalid/off raw values must map to null profile");
    }
    if (NetflixHdrSettings.profileFor("oppo_find_n3") == null)
      throw new AssertionError("expected oppo_find_n3 profile");

    // 2. Shell syntax: every writer and reader script must pass `sh -n`.
    NetflixHdrRepository syntax =
        new NetflixHdrRepository(
            new RootExecutor(
                () -> new ProcessBuilder("sh", "-n").redirectErrorStream(true).start()));
    syntax.setPreset(NetflixHdrSettings.OFF);
    for (NetflixHdrSettings.Profile p : NetflixHdrSettings.PROFILES) syntax.setPreset(p.id);
    syntax.setHevcEnabled(true);
    syntax.setHevcEnabled(false);
    syntax.enableVectorScope();
    syntax.clearNetflixData();
    NetflixHdrRepository.Status empty = syntax.read();
    if (empty.enabled()
        || empty.hevcEnabled
        || empty.anyEnabled()
        || empty.netflixInstalled
        || empty.vectorReady()
        || empty.widevineL1())
      throw new AssertionError("empty read must default safely off");

    // 2b. HEVC flag parsing.
    if (NetflixHdrSettings.hevcEnabled(null)
        || NetflixHdrSettings.hevcEnabled("")
        || NetflixHdrSettings.hevcEnabled("0")
        || NetflixHdrSettings.hevcEnabled("false")
        || !NetflixHdrSettings.hevcEnabled("1")
        || !NetflixHdrSettings.hevcEnabled(" 1 ")
        || !NetflixHdrSettings.hevcEnabled("true")) {
      throw new AssertionError("hevcEnabled parsing mismatch");
    }

    // 3. ESN redaction: keep model + systemId, never leak the unique device hash.
    String fullEsn =
        "NFANDROID1-PXA-T-OPPO=OPD2515-40625-0202D3TBE52J6Q1EEITTCFHVRGF9H96F4QKLER94NOENGANRHK";
    String redacted = NetflixHdrRepository.redactEsn(fullEsn);
    if (!redacted.equals("NFANDROID1-PXA-T-OPPO=OPD2515-40625"))
      throw new AssertionError("unexpected redacted ESN: " + redacted);

    // 4. Parse realistic OPD2515 output (L1 intact, no HDR flag, Netflix not yet in Vector scope).
    String stockOut =
        "@@prop\n\n"
            + "@@installed\nyes\n"
            + "@@modules\n{\"data\":[{\"PACKAGE\":\"dev.mokomis.oppopilot\",\"UID\":10344,\"STATUS\":\"enabled\"}],\"success\":true}\n"
            + "@@scope\n{\"data\":[{\"APP_PACKAGE\":\"system\",\"USER_ID\":0}],\"success\":true}\n"
            + "@@log\n"
            + "@@prefs\n"
            + "    <string name=\"nf_drm_crypto_provider\">WIDEVINE_L1</string>\n"
            + "    <string name=\"nf_drm_system_id\">40625</string>\n"
            + "    <string name=\"nf_drm_esn\">"
            + fullEsn
            + "</string>\n"
            + "    <string name=\"deviceConfig\">{&quot;enableWidevineL1&quot;:true,&quot;enableAV1&quot;:true}</string>\n";
    NetflixHdrRepository.Status st = NetflixHdrRepository.parse(stockOut);
    if (st.enabled()
        || !st.netflixInstalled
        || !st.widevineL1()
        || !"40625".equals(st.systemId)
        || st.hasHdrFlag()
        || st.vectorReady()
        || !Boolean.FALSE.equals(st.inVectorScope)
        || !"NFANDROID1-PXA-T-OPPO=OPD2515-40625".equals(st.esnPrefix)) {
      throw new AssertionError("stock parse mismatch");
    }

    // 5. Parse active spoof with HDR flag + HEVC enabled + Vector scope + Vector log lines.
    String hdrOut =
        "@@prop\noppo_find_n3\n"
            + "@@hevc\n1\n"
            + "@@installed\nyes\n"
            + "@@modules\n{\"data\":[{\"PACKAGE\":\"dev.mokomis.oppopilot\",\"UID\":10344,\"STATUS\":\"enabled\"}],\"success\":true}\n"
            + "@@scope\n{\"data\":[{\"APP_PACKAGE\":\"com.netflix.mediaclient\",\"USER_ID\":0}],\"success\":true}\n"
            + "@@log\n"
            + "[ I/VectorContext ] dev.mokomis.oppopilot: Netflix HDR spoof active: oppo_find_n3 (OPPO/CPH2499)\n"
            + "[ I/VectorContext ] dev.mokomis.oppopilot: Netflix HEVC override active: o.kkM.r() (original=false -> true)\n"
            + "@@prefs\n"
            + "    <string name=\"nf_drm_crypto_provider\">WIDEVINE_L1</string>\n"
            + "    <string name=\"nf_drm_system_id\">40625</string>\n"
            + "    <string name=\"deviceConfig\">{&quot;enableWidevineL1&quot;:true,&quot;hdr10&quot;:true}</string>\n";
    NetflixHdrRepository.Status hdr = NetflixHdrRepository.parse(hdrOut);
    if (!hdr.enabled()
        || !hdr.hevcEnabled
        || !hdr.anyEnabled()
        || !"oppo_find_n3".equals(hdr.presetId)
        || !hdr.vectorReady()
        || !hdr.hasHdrFlag()
        || !hdr.lastHookLine.startsWith("Netflix HDR spoof active: oppo_find_n3")
        || !hdr.lastHevcHookLine.startsWith("Netflix HEVC override active: o.kkM.r()")) {
      throw new AssertionError(
          "active HDR/HEVC parse mismatch: " + hdr.lastHookLine + " / " + hdr.lastHevcHookLine);
    }

    // 6. Vector CLI error must report unknown scope (null), never silently ready.
    NetflixHdrRepository.Status cliErr =
        NetflixHdrRepository.parse(
            "@@prop\noppo_find_n3\n@@hevc\n1\n@@installed\nyes\n@@modules\nConnection refused\n@@scope\nConnection refused\n");
    if (cliErr.inVectorScope != null || cliErr.vectorReady() || !cliErr.hevcEnabled)
      throw new AssertionError("CLI error must produce unknown scope while keeping hevcEnabled");

    // 7. Structural DEX scanner: synthetic valid DEX pair resolves exact impl class and ()Z method.
    byte[] syntheticImplDex = buildSyntheticImplDex("Lo/FakeImpl;", "Lo/FakeIface;", "checkHevc", false);
    byte[] syntheticCallerDex = buildSyntheticCallerDex("Lo/FakeIface;", "checkHevc", true);
    NetflixHevcDex.Result scanOk =
        NetflixHevcDex.scanDexBytes(
            Arrays.asList(new byte[] {1, 2, 3}, syntheticCallerDex, syntheticImplDex));
    if (scanOk.target == null
        || !"o.FakeImpl".equals(scanOk.target.implClassName())
        || !"checkHevc".equals(scanOk.target.methodName)
        || !scanOk.concreteVerified
        || scanOk.dexScanned != 3
        || scanOk.dexParsed != 2) {
      throw new AssertionError("synthetic DEX scan failed: target=" + scanOk.target);
    }

    // 8. Structural DEX scanner: must fail closed when anchors are ambiguous or method is abstract.
    NetflixHevcDex.Result dupImpl =
        NetflixHevcDex.scanDexBytes(Arrays.asList(syntheticCallerDex, syntheticImplDex, syntheticImplDex));
    if (dupImpl.target != null || dupImpl.implHits != 2)
      throw new AssertionError("duplicate impl must fail closed");

    byte[] abstractImplDex = buildSyntheticImplDex("Lo/FakeImpl;", "Lo/FakeIface;", "checkHevc", true);
    NetflixHevcDex.Result absRes =
        NetflixHevcDex.scanDexBytes(Arrays.asList(syntheticCallerDex, abstractImplDex));
    if (absRes.target != null || absRes.concreteVerified)
      throw new AssertionError("abstract method must fail closed");

    byte[] missingHdr10Dex = buildSyntheticCallerDex("Lo/FakeIface;", "checkHevc", false);
    NetflixHevcDex.Result noHdr10 =
        NetflixHevcDex.scanDexBytes(Arrays.asList(missingHdr10Dex, syntheticImplDex));
    if (noHdr10.target != null)
      throw new AssertionError("caller missing enableHdr10 anchor must fail closed");

    System.out.println(
        "PASS: Netflix HDR/HEVC settings, shell syntax, ESN redaction, parsing and DEX scanner");
  }

  /** Builds a minimal valid DEX with implDesc implementing ifaceDesc and declaring methodName()Z. */
  private static byte[] buildSyntheticImplDex(
      String implDesc, String ifaceDesc, String methodName, boolean abstractMethod) {
    List<String> strings =
        Arrays.asList(
            "<clinit>",
            NetflixHevcDex.ANCHOR_IMPL,
            "Ljava/lang/Object;",
            implDesc,
            ifaceDesc,
            "V",
            "Z",
            methodName);
    strings = new ArrayList<>(new TreeSet<>(strings));
    List<String> types =
        Arrays.asList("Ljava/lang/Object;", implDesc, ifaceDesc, "V", "Z");
    types = new ArrayList<>(new TreeSet<>(types));
    // protos: ()V, ()Z
    int vTid = types.indexOf("V"), zTid = types.indexOf("Z");
    int[][] protos = {
      {strings.indexOf("V"), vTid, 0},
      {strings.indexOf("Z"), zTid, 0}
    };
    int implTid = types.indexOf(implDesc);
    int ifaceTid = types.indexOf(ifaceDesc);
    int objTid = types.indexOf("Ljava/lang/Object;");
    int clinitSid = strings.indexOf("<clinit>");
    int anchorSid = strings.indexOf(NetflixHevcDex.ANCHOR_IMPL);
    int mNameSid = strings.indexOf(methodName);

    // methods sorted by (class_idx, name_idx, proto_idx)
    int[][] methods =
        clinitSid < mNameSid
            ? new int[][] {{implTid, 0, clinitSid}, {implTid, 1, mNameSid}}
            : new int[][] {{implTid, 1, mNameSid}, {implTid, 0, clinitSid}};
    int clinitMid = clinitSid < mNameSid ? 0 : 1;
    int targetMid = clinitSid < mNameSid ? 1 : 0;

    short[] clinitCode = {0x001a, (short) anchorSid, 0x000e};
    short[] targetCode = {0x0012, 0x000f}; // const/4 v0, 0; return v0

    return assembleSingleClassDex(
        strings,
        types,
        protos,
        methods,
        implTid,
        objTid,
        new int[] {ifaceTid},
        new int[][] {
          {clinitMid, 0x10008, 0},
        },
        new int[][] {
          {targetMid, abstractMethod ? 0x0401 : 0x0001, abstractMethod ? -1 : 1},
        },
        new short[][] {clinitCode, targetCode});
  }

  /** Builds a minimal valid DEX with a caller invoking ifaceDesc->methodName()Z before isHevcEnabled. */
  private static byte[] buildSyntheticCallerDex(
      String ifaceDesc, String methodName, boolean includeHdr10) {
    List<String> rawStrings =
        new ArrayList<>(
            Arrays.asList(
                "Ljava/lang/Object;",
                "Lo/FakeCaller;",
                ifaceDesc,
                "V",
                "Z",
                "d",
                methodName,
                NetflixHevcDex.ANCHOR_HEVC));
    if (includeHdr10) rawStrings.add(NetflixHevcDex.ANCHOR_HDR10);
    List<String> strings = new ArrayList<>(new TreeSet<>(rawStrings));
    List<String> types =
        new ArrayList<>(
            new TreeSet<>(Arrays.asList("Ljava/lang/Object;", "Lo/FakeCaller;", ifaceDesc, "V", "Z")));
    int vTid = types.indexOf("V"), zTid = types.indexOf("Z");
    int[][] protos = {
      {strings.indexOf("V"), vTid, 0},
      {strings.indexOf("Z"), zTid, 0}
    };
    int callerTid = types.indexOf("Lo/FakeCaller;");
    int ifaceTid = types.indexOf(ifaceDesc);
    int objTid = types.indexOf("Ljava/lang/Object;");
    int dSid = strings.indexOf("d");
    int mSid = strings.indexOf(methodName);

    int[][] methods =
        callerTid < ifaceTid
            ? new int[][] {{callerTid, 0, dSid}, {ifaceTid, 1, mSid}}
            : new int[][] {{ifaceTid, 1, mSid}, {callerTid, 0, dSid}};
    int callerMid = callerTid < ifaceTid ? 0 : 1;
    int invokeMid = callerTid < ifaceTid ? 1 : 0;

    int hevcSid = strings.indexOf(NetflixHevcDex.ANCHOR_HEVC);
    short[] code;
    if (includeHdr10) {
      int hdr10Sid = strings.indexOf(NetflixHevcDex.ANCHOR_HDR10);
      code =
          new short[] {
            0x1072, (short) invokeMid, 0x0000, // invoke-interface {v0}, iface->methodName()Z
            0x000a, // move-result v0
            0x011a, (short) hevcSid, // const-string v1, "isHevcEnabled"
            0x011a, (short) hdr10Sid, // const-string v1, "enableHdr10"
            0x000e // return-void
          };
    } else {
      code =
          new short[] {
            0x1072, (short) invokeMid, 0x0000,
            0x000a,
            0x011a, (short) hevcSid,
            0x000e
          };
    }

    return assembleSingleClassDex(
        strings,
        types,
        protos,
        methods,
        callerTid,
        objTid,
        new int[0],
        new int[][] {{callerMid, 0x0009, 0}},
        new int[0][],
        new short[][] {code});
  }

  private static byte[] assembleSingleClassDex(
      List<String> strings,
      List<String> types,
      int[][] protos,
      int[][] methods,
      int classTid,
      int superTid,
      int[] ifaces,
      int[][] directMethods,
      int[][] virtualMethods,
      short[][] codeBodies) {
    ByteArrayOutputStream data = new ByteArrayOutputStream();
    int headerSize = 112;
    int strIdsOff = headerSize;
    int typeIdsOff = strIdsOff + strings.size() * 4;
    int protoIdsOff = typeIdsOff + types.size() * 4;
    int methIdsOff = protoIdsOff + protos.length * 12;
    int clsDefsOff = methIdsOff + methods.length * 8;
    int dataBase = (clsDefsOff + 32 + 3) & ~3;

    // 1. String data items
    int[] strDataOffs = new int[strings.size()];
    for (int i = 0; i < strings.size(); i++) {
      strDataOffs[i] = dataBase + data.size();
      byte[] utf = strings.get(i).getBytes(StandardCharsets.UTF_8);
      writeUleb(data, strings.get(i).length());
      data.write(utf, 0, utf.length);
      data.write(0);
    }

    // 2. Interfaces type_list (4-byte aligned)
    align4(data, dataBase);
    int ifacesOff = 0;
    if (ifaces.length > 0) {
      ifacesOff = dataBase + data.size();
      writeInt(data, ifaces.length);
      for (int t : ifaces) writeShort(data, t);
    }

    // 3. Code items (4-byte aligned)
    int[] codeOffs = new int[codeBodies.length];
    for (int i = 0; i < codeBodies.length; i++) {
      align4(data, dataBase);
      codeOffs[i] = dataBase + data.size();
      writeShort(data, 4); // registers_size
      writeShort(data, 1); // ins_size
      writeShort(data, 1); // outs_size
      writeShort(data, 0); // tries_size
      writeInt(data, 0); // debug_info_off
      writeInt(data, codeBodies[i].length);
      for (short u : codeBodies[i]) writeShort(data, u & 0xffff);
    }

    // 4. class_data_item
    int classDataOff = dataBase + data.size();
    writeUleb(data, 0); // static_fields
    writeUleb(data, 0); // instance_fields
    writeUleb(data, directMethods.length);
    writeUleb(data, virtualMethods.length);
    for (int[][] list : new int[][][] {directMethods, virtualMethods}) {
      int prev = 0;
      for (int[] entry : list) {
        writeUleb(data, entry[0] - prev);
        prev = entry[0];
        writeUleb(data, entry[1]);
        writeUleb(data, entry[2] < 0 ? 0 : codeOffs[entry[2]]);
      }
    }

    byte[] tail = data.toByteArray();
    int totalSize = dataBase + tail.length;
    ByteBuffer bb = ByteBuffer.allocate(totalSize).order(ByteOrder.LITTLE_ENDIAN);
    bb.put("dex\n035\0".getBytes(StandardCharsets.US_ASCII));
    bb.putInt(32, totalSize);
    bb.putInt(36, headerSize);
    bb.putInt(40, 0x12345678);
    bb.putInt(56, strings.size());
    bb.putInt(60, strIdsOff);
    bb.putInt(64, types.size());
    bb.putInt(68, typeIdsOff);
    bb.putInt(72, protos.length);
    bb.putInt(76, protoIdsOff);
    bb.putInt(88, methods.length);
    bb.putInt(92, methIdsOff);
    bb.putInt(96, 1);
    bb.putInt(100, clsDefsOff);

    for (int i = 0; i < strings.size(); i++) bb.putInt(strIdsOff + i * 4, strDataOffs[i]);
    for (int i = 0; i < types.size(); i++)
      bb.putInt(typeIdsOff + i * 4, strings.indexOf(types.get(i)));
    for (int i = 0; i < protos.length; i++) {
      bb.putInt(protoIdsOff + i * 12, protos[i][0]);
      bb.putInt(protoIdsOff + i * 12 + 4, protos[i][1]);
      bb.putInt(protoIdsOff + i * 12 + 8, protos[i][2]);
    }
    for (int i = 0; i < methods.length; i++) {
      bb.putShort(methIdsOff + i * 8, (short) methods[i][0]);
      bb.putShort(methIdsOff + i * 8 + 2, (short) methods[i][1]);
      bb.putInt(methIdsOff + i * 8 + 4, methods[i][2]);
    }
    bb.putInt(clsDefsOff, classTid);
    bb.putInt(clsDefsOff + 4, 1);
    bb.putInt(clsDefsOff + 8, superTid);
    bb.putInt(clsDefsOff + 12, ifacesOff);
    bb.putInt(clsDefsOff + 16, -1);
    bb.putInt(clsDefsOff + 20, 0);
    bb.putInt(clsDefsOff + 24, classDataOff);
    bb.putInt(clsDefsOff + 28, 0);

    System.arraycopy(tail, 0, bb.array(), dataBase, tail.length);
    return bb.array();
  }

  private static void align4(ByteArrayOutputStream out, int base) {
    while (((base + out.size()) & 3) != 0) out.write(0);
  }

  private static void writeUleb(ByteArrayOutputStream out, int v) {
    int rem = v;
    do {
      int b = rem & 0x7f;
      rem >>>= 7;
      if (rem != 0) b |= 0x80;
      out.write(b);
    } while (rem != 0);
  }

  private static void writeShort(ByteArrayOutputStream out, int v) {
    out.write(v & 0xff);
    out.write((v >>> 8) & 0xff);
  }

  private static void writeInt(ByteArrayOutputStream out, int v) {
    out.write(v & 0xff);
    out.write((v >>> 8) & 0xff);
    out.write((v >>> 16) & 0xff);
    out.write((v >>> 24) & 0xff);
  }
}
