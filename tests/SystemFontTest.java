package dev.mokomis.oppopilot.display;

import dev.mokomis.oppopilot.core.*;
import java.io.*;
import java.nio.charset.StandardCharsets;

public final class SystemFontTest {
  public static void main(String[] args) throws Exception {
    File tmpDir = new File("build/jvm-tests/font-fixtures");
    tmpDir.mkdirs();

    // 1. Corrupt and TTC files must be rejected cleanly.
    File bad = new File(tmpDir, "bad.ttf");
    writeBytes(bad, "not a font at all".getBytes(StandardCharsets.US_ASCII));
    expectIoError(bad, "garbage");

    File ttc = new File(tmpDir, "coll.ttc");
    writeBytes(ttc, new byte[] {'t', 't', 'c', 'f', 0, 1, 0, 0, 0, 0, 0, 2});
    expectIoError(ttc, "ttc");

    // 2. Minimal valid TTF fixtures: Latin-only static vs Korean+Latin variable (wght).
    File latinOnly = new File(tmpDir, "latin.ttf");
    writeSyntheticTtf(latinOnly, false, false, false);
    FontInspector.Info latInfo = FontInspector.inspect(latinOnly);
    if (!"TTF".equals(latInfo.format) || latInfo.hasKorean || !latInfo.hasLatin || latInfo.hasWghtAxis)
      throw new AssertionError("unexpected latin-only info: " + latInfo.summary());

    File krVar = new File(tmpDir, "krvar.ttf");
    writeSyntheticTtf(krVar, true, true, false);
    FontInspector.Info krInfo = FontInspector.inspect(krVar);
    if (!krInfo.hasKorean || !krInfo.hasLatin || !krInfo.hasWghtAxis || krInfo.hasItalAxis)
      throw new AssertionError("unexpected kr-var info: " + krInfo.summary());

    // 3. Compatibility checks prevent blanking out Korean text with a Latin-only font.
    for (String badScope : new String[] {FontInspector.SCOPE_ALL, FontInspector.SCOPE_KOREAN, "all; reboot"}) {
      try {
        FontInspector.checkCompatibility(latInfo, badScope);
        throw new AssertionError("should reject scope " + badScope + " for Latin-only font");
      } catch (IllegalArgumentException expected) {
      }
    }
    FontInspector.checkCompatibility(latInfo, FontInspector.SCOPE_LATIN);
    FontInspector.checkCompatibility(krInfo, FontInspector.SCOPE_ALL);
    FontInspector.checkCompatibility(krInfo, FontInspector.SCOPE_KOREAN);

    // 4. XML patching: verify Korean index="1" removal, emoji/JA/serif preservation, static vs VF axes.
    String fallbackXml =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
            + "<familyset>\n"
            + "  <family name=\"sans-serif\">\n"
            + "    <font supportedAxes=\"wght,ital\">\n"
            + "      Roboto-Regular.ttf\n"
            + "      <axis tag=\"wdth\" stylevalue=\"100.0\"/>\n"
            + "    </font>\n"
            + "  </family>\n"
            + "  <family lang=\"ja\">\n"
            + "    <font weight=\"400\" style=\"normal\" index=\"0\" supportedAxes=\"wght\">NotoSansCJK-Regular.ttc</font>\n"
            + "  </family>\n"
            + "  <family lang=\"ko\">\n"
            + "    <font weight=\"400\" style=\"normal\" index=\"1\" supportedAxes=\"wght\">NotoSansCJK-Regular.ttc</font>\n"
            + "    <font weight=\"400\" style=\"normal\" index=\"1\" fallbackFor=\"serif\">NotoSerifCJK-Regular.ttc</font>\n"
            + "  </family>\n"
            + "  <family lang=\"und-Zsye\">\n"
            + "    <font weight=\"400\" style=\"normal\">NotoColorEmoji.ttf</font>\n"
            + "  </family>\n"
            + "</familyset>\n";

    String patchedAllStatic =
        FontInspector.patchFontXml(
            fallbackXml, FontInspector.SCOPE_ALL, "SysSans-En-Regular.ttf", true, false, false);
    if (patchedAllStatic.contains("supportedAxes=\"wght,ital\"")
        || !patchedAllStatic.contains("<font weight=\"400\" style=\"normal\">SysSans-En-Regular.ttf</font>")
        || !patchedAllStatic.contains("NotoSerifCJK-Regular.ttc")
        || !patchedAllStatic.contains("NotoColorEmoji.ttf")
        || !patchedAllStatic.contains("index=\"0\"")) {
      throw new AssertionError("ALL static patch unexpected:\n" + patchedAllStatic);
    }

    String patchedKoVar =
        FontInspector.patchFontXml(
            fallbackXml, FontInspector.SCOPE_KOREAN, "OplusOSUI-XThin.ttf", true, true, false);
    if (!patchedKoVar.contains("supportedAxes=\"wght,ital\"")
        || !patchedKoVar.contains("supportedAxes=\"wght\">OplusOSUI-XThin.ttf</font>")
        || !patchedKoVar.contains("NotoSerifCJK-Regular.ttc")) {
      throw new AssertionError("KO var patch unexpected:\n" + patchedKoVar);
    }

    String patchedLatVar =
        FontInspector.patchFontXml(
            fallbackXml, FontInspector.SCOPE_LATIN, "SysSans-En-Regular.ttf", true, true, false);
    if (patchedLatVar.contains("supportedAxes=\"wght,ital\"")
        || !patchedLatVar.contains("supportedAxes=\"wght\"")
        || !patchedLatVar.contains("index=\"1\" supportedAxes=\"wght\">NotoSansCJK-Regular.ttc")) {
      throw new AssertionError("LATIN var patch unexpected:\n" + patchedLatVar);
    }

    // 4b. Pre-existing style/weight attributes on sans-serif <font> must NOT produce duplicate attributes,
    //     and malformed XML must be rejected before any bind-mount.
    String preAttrXml =
        "<?xml version=\"1.0\" encoding=\"utf-8\"?>\n"
            + "<familyset>\n"
            + "  <family name=\"sans-serif\">\n"
            + "    <font style=\"normal\" supportedAxes=\"wght,ital\">Roboto-Regular.ttf</font>\n"
            + "  </family>\n"
            + "  <family lang=\"ko\">\n"
            + "    <font weight=\"400\" style=\"normal\" index=\"1\">NotoSansCJK-Regular.ttc</font>\n"
            + "  </family>\n"
            + "</familyset>\n";
    String patchedPreAttr =
        FontInspector.patchFontXml(
            preAttrXml, FontInspector.SCOPE_ALL, "SysSans-En-Regular.ttf", true, false, false);
    if (patchedPreAttr.contains("style=\"normal\" style=\"normal\"")
        || !patchedPreAttr.contains("weight=\"400\"")) {
      throw new AssertionError("pre-existing style attribute duplicated:\n" + patchedPreAttr);
    }
    try {
      FontInspector.patchFontXml(
          "<familyset><family name=\"sans-serif\"><font supportedAxes=\"wght\">Broken</family></familyset>",
          FontInspector.SCOPE_LATIN,
          "SysSans-En-Regular.ttf",
          true,
          false,
          false);
      throw new AssertionError("malformed XML was not rejected");
    } catch (IllegalStateException expected) {
    }

    // 5. Shell script syntax (`sh -n`) for font.sh and repository commands.
    Process shCheck =
        new ProcessBuilder("sh", "-n", "features/display/src/main/assets/oppopilot/display/font.sh")
            .redirectErrorStream(true)
            .start();
    if (shCheck.waitFor() != 0) throw new AssertionError("font.sh failed sh -n");

    AssetSource assets =
        path -> java.nio.file.Files.readAllBytes(java.nio.file.Paths.get("features/display/src/main/assets/" + path));
    SystemFontRepository syntax =
        new SystemFontRepository(
            new RootExecutor(
                () -> new ProcessBuilder("sh", "-n").redirectErrorStream(true).start()),
            assets);
    syntax.read();
    syntax.reapplySaved();
    syntax.setBootPersistence(true);
    syntax.setBootPersistence(false);
    syntax.restore(true);

    // 5b. Dry-run boot-loop tripwire in font.sh:
    //     - fresh apply stays opt-in (no boot hook created)
    //     - boot-enable installs post-fs-data.d + service.d hooks
    //     - first `boot` writes boot-pending and mounts; a second `boot` while boot-pending
    //       still exists (previous boot failed to finish) disables auto-apply and skips mounting.
    File dryRoot = new File(tmpDir, "dry-boot");
    File dryFontDir = new File(dryRoot, "fonts");
    File dryPostFsDir = new File(dryRoot, "post-fs-data.d");
    File drySvcDir = new File(dryRoot, "service.d");
    dryFontDir.mkdirs();
    File dryPostFs = new File(dryPostFsDir, "oppopilot_fonts.sh");
    File drySvc = new File(drySvcDir, "oppopilot_fonts.sh");
    dryPostFs.delete();
    drySvc.delete();
    dryPostFsDir.delete();
    drySvcDir.delete();
    new File(dryFontDir, "boot-enabled").delete();
    new File(dryFontDir, "boot-pending").delete();
    writeBytes(new File(dryFontDir, "custom.ttf"), "ttf".getBytes(StandardCharsets.US_ASCII));
    writeBytes(
        new File(dryFontDir, "mounts.list"),
        (dryFontDir.getAbsolutePath().replace('\\', '/') + "/custom.ttf|/system/fonts/Roboto-Regular.ttf\n")
            .getBytes(StandardCharsets.UTF_8));

    String applyOut = runFontDry(dryFontDir, dryPostFs, drySvc, "apply");
    if (!applyOut.contains("applied 1") || dryPostFs.exists() || new File(dryFontDir, "boot-enabled").exists()) {
      throw new AssertionError("fresh apply must stay opt-in for cold boot: " + applyOut);
    }

    String enableOut = runFontDry(dryFontDir, dryPostFs, drySvc, "boot-enable");
    if (!enableOut.contains("boot-enabled") || !dryPostFs.isFile() || !drySvc.isFile()) {
      throw new AssertionError("boot-enable did not install hooks: " + enableOut);
    }

    String boot1 = runFontDry(dryFontDir, dryPostFs, drySvc, "boot");
    if (!boot1.contains("boot-applied 1") || !new File(dryFontDir, "boot-pending").isFile()) {
      throw new AssertionError("first boot must apply and write boot-pending: " + boot1);
    }

    String boot2 = runFontDry(dryFontDir, dryPostFs, drySvc, "boot");
    if (!boot2.contains("skipped-bootloop-guard")
        || new File(dryFontDir, "boot-enabled").exists()
        || dryPostFs.exists()
        || drySvc.exists()) {
      throw new AssertionError("second boot with boot-pending must trip guard: " + boot2);
    }

    // 6. Status parsing.
    SystemFontRepository.Status st =
        SystemFontRepository.parse(
            "@@mounts\n/system/fonts/Roboto-Regular.ttf\n/system/etc/font_fallback.xml\n"
                + "@@saved\nyes\n"
                + "@@boot\nyes\n"
                + "@@pending\nyes\n"
                + "@@meta\nname=PretendardVariable.ttf\nscope=all\nsummary=TTF · Variable (wght)\n"
                + "@@status\nactive 7\n");
    if (!st.mounted()
        || st.activeMountCount != 2
        || !st.hasSavedFont
        || !st.bootEnabled
        || !st.bootPending
        || !"PretendardVariable.ttf".equals(st.savedName)
        || !FontInspector.SCOPE_ALL.equals(st.savedScope)) {
      throw new AssertionError("font status parse mismatch");
    }

    System.out.println("PASS: font inspection, XML patching, shell syntax, boot guard and status parsing");
  }

  private static String runFontDry(File fontDir, File postFs, File svc, String arg) throws Exception {
    ProcessBuilder pb =
        new ProcessBuilder("sh", "features/display/src/main/assets/oppopilot/display/font.sh", arg);
    pb.redirectErrorStream(true);
    pb.environment().put("FONT_DRY", "1");
    pb.environment().put("FONT_DIR", fontDir.getAbsolutePath().replace('\\', '/'));
    pb.environment().put("FONT_POST_FS", postFs.getAbsolutePath().replace('\\', '/'));
    pb.environment().put("FONT_SERVICE", svc.getAbsolutePath().replace('\\', '/'));
    Process p = pb.start();
    String out = new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
    if (p.waitFor() != 0) throw new AssertionError("font.sh " + arg + " failed: " + out);
    return out;
  }

  private static void expectIoError(File f, String label) {
    try {
      FontInspector.inspect(f);
      throw new AssertionError("expected IOException for " + label);
    } catch (IOException expected) {
    }
  }

  private static void writeBytes(File f, byte[] data) throws IOException {
    try (FileOutputStream os = new FileOutputStream(f)) {
      os.write(data);
    }
  }

  /** Builds a minimal valid SFNT TrueType binary with cmap format 4 and optional fvar table. */
  private static void writeSyntheticTtf(File f, boolean includeHangul, boolean hasWght, boolean hasItal)
      throws IOException {
    ByteArrayOutputStream cmap = new ByteArrayOutputStream();
    DataOutputStream cd = new DataOutputStream(cmap);
    cd.writeShort(0); // version
    cd.writeShort(1); // numSubtables
    cd.writeShort(3); // platform Windows
    cd.writeShort(1); // encoding Unicode BMP
    cd.writeInt(12); // subtable offset

    // Format 4 subtable: segments [0x0030..0x007A], optional [0xAC00..0xD7A3], sentinel [0xFFFF]
    int segCount = includeHangul ? 3 : 2;
    int subLen = 16 + segCount * 8;
    cd.writeShort(4); // format
    cd.writeShort(subLen);
    cd.writeShort(0); // language
    cd.writeShort(segCount * 2);
    cd.writeShort(4); // searchRange
    cd.writeShort(1); // entrySelector
    cd.writeShort(0); // rangeShift
    // endCode
    cd.writeShort(0x007A);
    if (includeHangul) cd.writeShort(0xD7A3);
    cd.writeShort(0xFFFF);
    cd.writeShort(0); // reservedPad
    // startCode
    cd.writeShort(0x0030);
    if (includeHangul) cd.writeShort(0xAC00);
    cd.writeShort(0xFFFF);
    // idDelta (ensure glyphId != 0)
    cd.writeShort(1);
    if (includeHangul) cd.writeShort(1);
    cd.writeShort(1);
    // idRangeOffset (0 = direct delta)
    for (int i = 0; i < segCount; i++) cd.writeShort(0);
    cd.flush();
    byte[] cmapBytes = cmap.toByteArray();

    byte[] fvarBytes = null;
    if (hasWght || hasItal) {
      int axes = (hasWght ? 1 : 0) + (hasItal ? 1 : 0);
      ByteArrayOutputStream fvar = new ByteArrayOutputStream();
      DataOutputStream fd = new DataOutputStream(fvar);
      fd.writeShort(1); // major
      fd.writeShort(0); // minor
      fd.writeShort(16); // axesArrayOffset
      fd.writeShort(2); // reserved
      fd.writeShort(axes);
      fd.writeShort(20); // axisSize
      fd.writeShort(0); // instanceCount
      fd.writeShort(0); // instanceSize
      if (hasWght) {
        fd.writeBytes("wght");
        fd.write(new byte[16]);
      }
      if (hasItal) {
        fd.writeBytes("ital");
        fd.write(new byte[16]);
      }
      fd.flush();
      fvarBytes = fvar.toByteArray();
    }

    int numTables = fvarBytes != null ? 2 : 1;
    int headerSize = 12 + numTables * 16;
    ByteArrayOutputStream out = new ByteArrayOutputStream();
    DataOutputStream d = new DataOutputStream(out);
    d.writeInt(0x00010000);
    d.writeShort(numTables);
    d.writeShort(16);
    d.writeShort(0);
    d.writeShort(0);
    // cmap entry
    d.writeBytes("cmap");
    d.writeInt(0);
    d.writeInt(headerSize);
    d.writeInt(cmapBytes.length);
    if (fvarBytes != null) {
      d.writeBytes("fvar");
      d.writeInt(0);
      d.writeInt(headerSize + cmapBytes.length);
      d.writeInt(fvarBytes.length);
    }
    d.write(cmapBytes);
    if (fvarBytes != null) d.write(fvarBytes);
    d.flush();
    writeBytes(f, out.toByteArray());
  }
}
