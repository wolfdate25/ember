package dev.mokomis.oppopilot.tests;

import dev.mokomis.oppopilot.core.Firmware;
import java.nio.file.*;

/**
 * Firmware gate: each ColorOS major is accepted only with its own Android release, and the Java
 * rule, the root-shell rule and the standalone GPU boot helper agree on every case.
 */
public final class FirmwareTest {
  static void check(boolean value, String what) {
    if (!value) throw new AssertionError(what);
  }

  private static final Object[][] CASES = {
    {36, "V16.1.0", false}, // ColorOS 16: no longer supported (driver patch is ColorOS 17 only)
    {36, "16", false},
    {37, "V17.0.0", true},
    {37, "V17", true},
    {37, "17.0", true},
    {37, "V16.1.0", false}, // ColorOS 16 on Android 17: mismatched
    {36, "V17.0.0", false}, // ColorOS 17 on Android 16: mismatched
    {38, "V18.0.0", false},
    {35, "V15.0.0", false},
    {37, "", false},
    {37, "V170", false},
    {37, "V1.7", false},
    {37, "V17.0.0;x", true}, // ".*" tail is accepted by both, as before; nothing is interpolated
  };

  /** Runs a snippet under sh with getprop faked; returns the exit status. */
  static int shell(String snippet, String model, int sdk, String rom) throws Exception {
    String fake =
        "getprop() { case \"$1\" in ro.product.model) printf '%s\\n' \"$MODEL\" ;;"
            + " ro.build.version.sdk) echo "
            + sdk
            + " ;; ro.build.version.oplusrom) printf '%s\\n' \"$ROM\" ;; esac; }\n";
    ProcessBuilder pb = new ProcessBuilder("sh");
    pb.environment().put("MODEL", model);
    pb.environment().put("ROM", rom);
    pb.redirectErrorStream(true);
    Process p = pb.start();
    try (java.io.OutputStream out = p.getOutputStream()) {
      out.write((fake + snippet + "\n").getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    p.getInputStream().readAllBytes();
    return p.waitFor();
  }

  static int shell(String snippet, int sdk, String rom) throws Exception {
    return shell(snippet, "OPD2515", sdk, rom);
  }

  public static void main(String[] args) throws Exception {
    Path gpuBoot = Paths.get("features/gpu/src/main/assets/oppopilot/gpu/boot.sh");
    String boot = Files.readString(gpuBoot);
    // Only the gate: stop before the helper would look for a staged startup choice.
    String bootGate = boot.substring(0, boot.indexOf("D=/data/adb/oppopilot/gpu")) + "exit 0\n";
    for (Object[] c : CASES) {
      int sdk = (Integer) c[0];
      String rom = (String) c[1];
      boolean want = (Boolean) c[2];
      String label = sdk + "/" + rom;
      check(Firmware.supported(sdk, rom) == want, "Java rule " + label);
      check((shell(Firmware.shellTest(), "OPD2515", sdk, rom) == 0) == want, "root shell rule CN " + label);
      check((shell(Firmware.shellTest(), "OPD2516", sdk, rom) == 0) == want, "root shell rule GL " + label);
      check((shell(bootGate, "OPD2515", sdk, rom) == 0) == want, "GPU boot helper CN " + label);
      check((shell(bootGate, "OPD2516", sdk, rom) == 0) == want, "GPU boot helper GL " + label);
    }
    // Model variant gate: OPD2515 (CN) and OPD2516 (Global) accepted; others rejected everywhere.
    check(Firmware.variant("OPD2515") == Firmware.Variant.CN, "OPD2515 is CN");
    check(Firmware.variant("OPD2516") == Firmware.Variant.GLOBAL, "OPD2516 is GLOBAL");
    check(Firmware.variant("OPD9999") == null && !Firmware.supportedModel("OPD9999"), "unknown model rejected");
    check(Firmware.variant(null) == null && !Firmware.supportedModel(""), "null/empty model rejected");
    check(shell(Firmware.modelShellTest(), "OPD2515", 37, "V17.0.0") == 0, "shell model CN");
    check(shell(Firmware.modelShellTest(), "OPD2516", 37, "V17.0.0") == 0, "shell model GL");
    check(shell(Firmware.modelShellTest(), "OPD9999", 37, "V17.0.0") != 0, "shell model rejects other");
    check(shell(bootGate, "OPD9999", 37, "V17.0.0") != 0, "GPU boot helper rejects other model");
    check(
        Firmware.testedBuild("OPD2515_17.0.1.201(CN01)", Firmware.TESTED_KERNEL),
        "tested build CN 201");
    check(
        Firmware.testedBuild("OPD2516_17.0.1.200(EX01)", Firmware.TESTED_KERNEL),
        "tested build GL 200");
    check(
        !Firmware.testedBuild(
            "OPD2515_17.0.0.103(CN01)",
            "6.12.69-android16-6-g242e1a07f878-ab15865446-4k"),
        "untested build 103 rejected");
    check(!Firmware.testedBuild("OPD2515_17.0.0.103(CN01)", Firmware.TESTED_KERNEL), "103 build rejected");
    check(!Firmware.testedBuild("OPD2515_17.0.0.104(CN01)", Firmware.TESTED_KERNEL), "other build");
    check(!Firmware.testedBuild(Firmware.TESTED_BUILD, "6.12.70-android16"), "other kernel");
    check(Firmware.colorOsMajor("V17.0.0") == 17 && Firmware.colorOsMajor(null) == -1, "parse");
    check(!Firmware.supportedSdk(36) && Firmware.supportedSdk(37), "sdk 37 only");
    check(!Firmware.supportedSdk(35) && !Firmware.supportedSdk(38), "other sdk");
    // Every shipped boot helper must pass `sh -n`, enforce `set -eu`, and match Firmware.java's
    // model & ColorOS 17 gates so no script silently drifts across variants or OTAs.
    String[] bootScripts = {
      "features/gpu/src/main/assets/oppopilot/gpu/boot.sh",
      "features/controller/src/main/assets/oppopilot/controller/boot.sh",
      "features/wifi/src/main/assets/oppopilot/wifi/boot.sh",
      "features/audio/src/main/assets/oppopilot/audio/lhdc.sh",
      "features/display/src/main/assets/oppopilot/display/font.sh",
    };
    for (String rel : bootScripts) {
      String src = Files.readString(Paths.get(rel));
      check(src.contains("\nset -eu\n") || src.contains("\r\nset -eu\r\n"), rel + " missing set -eu");
      check(src.contains("OPD2515|OPD2516"), rel + " missing OPD2515|OPD2516 model gate");
      check(src.contains("37:V17|37:V17.*|37:17|37:17.*"), rel + " missing ColorOS 17 firmware gate");
      Process p = new ProcessBuilder("sh", "-n", rel).redirectErrorStream(true).start();
      String err = new String(p.getInputStream().readAllBytes());
      check(p.waitFor() == 0, rel + " failed sh -n: " + err);
    }
    System.out.println(
        "PASS: firmware gate accepts ColorOS 17/Android 17 only;"
            + " Java, root shell and all 5 boot helpers agree");
  }
}
