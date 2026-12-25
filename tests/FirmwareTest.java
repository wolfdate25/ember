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
  static int shell(String snippet, int sdk, String rom) throws Exception {
    String fake =
        "getprop() { case \"$1\" in ro.product.model) echo OPD2515 ;;"
            + " ro.build.version.sdk) echo "
            + sdk
            + " ;; ro.build.version.oplusrom) printf '%s\\n' \"$ROM\" ;; esac; }\n";
    ProcessBuilder pb = new ProcessBuilder("sh", "-c", fake + snippet);
    pb.environment().put("ROM", rom);
    pb.redirectErrorStream(true);
    Process p = pb.start();
    p.getInputStream().readAllBytes();
    return p.waitFor();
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
      check((shell(Firmware.shellTest(), sdk, rom) == 0) == want, "root shell rule " + label);
      check((shell(bootGate, sdk, rom) == 0) == want, "GPU boot helper " + label);
    }
    check(
        Firmware.testedBuild("OPD2515_17.0.1.201(CN01)", Firmware.TESTED_KERNEL),
        "tested build 201");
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
    System.out.println(
        "PASS: firmware gate accepts ColorOS 17/Android 17 only;"
            + " Java, root shell and GPU boot helper agree");
  }
}
