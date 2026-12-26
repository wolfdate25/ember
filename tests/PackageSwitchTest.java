package dev.mokomis.oppopilot.tests;

import dev.mokomis.oppopilot.core.*;
import java.nio.file.*;

/**
 * PackageSwitch against a fake `pm` keeping package states in a file: packages disabled outside
 * Ember are never recorded or re-enabled automatically; an explicit "all" re-enable restores them.
 */
public final class PackageSwitchTest {
  static void check(boolean value, String what) {
    if (!value) throw new AssertionError(what);
  }

  /** Fake pm: STATE has lines "pkg enabled|disabled"; supports list packages [-e|-d], disable-user, enable. */
  static final String FAKE_PM =
      "fail() { echo \"$*\"; exit 1; }\n"
          + "pm() {\n"
          + " case \"$1\" in\n"
          + "  list) shift 2; f=; case \"$1\" in -e) f=enabled; shift ;; -d) f=disabled; shift ;; esac\n"
          + "   awk -v p=\"$1\" -v f=\"$f\" '$1 == p && (f == \"\" || $2 == f) { print \"package:\" $1 }' \"$STATE\" ;;\n"
          + "  disable-user) p=$4; sed -i.bak \"s/^$p .*/$p disabled/\" \"$STATE\" ;;\n"
          + "  enable) p=$2; sed -i.bak \"s/^$p .*/$p enabled/\" \"$STATE\" ;;\n"
          + " esac\n"
          + "}\n";

  static String run(Path dir, String script) throws Exception {
    String posixDir = dir.toString().replace('\\', '/');
    ProcessBuilder pb = new ProcessBuilder("sh");
    pb.environment().put("STATE", dir.resolve("pm-state").toString().replace('\\', '/'));
    pb.redirectErrorStream(true);
    Process p = pb.start();
    try (java.io.OutputStream os = p.getOutputStream()) {
      os.write((FAKE_PM + script.replace("/data/adb/oppopilot", posixDir) + "\n")
          .getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
    String out = new String(p.getInputStream().readAllBytes());
    check(p.waitFor() == 0, "script failed: " + out);
    return out;
  }

  public static void main(String[] args) throws Exception {
    // Construction refuses unsafe identifiers before any shell text exists.
    for (String[] bad : new String[][] {{"/data/adb/oppopilot/x/y", "a.b; reboot"}, {"/tmp/x", "a.b"}})
      try {
        new PackageSwitch(null, bad[0], bad[1]);
        throw new AssertionError("accepted " + String.join(" ", bad));
      } catch (IllegalArgumentException expected) {
      }

    Path dir = Files.createTempDirectory("pkgswitch");
    Files.createDirectories(dir.resolve("google"));
    // a.one enabled, a.two already disabled by the user, a.three not installed
    Files.writeString(dir.resolve("pm-state"), "a.one enabled\na.two disabled\n");
    PackageSwitch sw = new PackageSwitch(null, "/data/adb/oppopilot/google/breeno-disabled", "a.one", "a.two", "a.three");

    PackageSwitch.State before = sw.parse(run(dir, sw.readScript()));
    check(before.states.get("a.one").equals("enabled") && before.states.get("a.three").equals("absent"), "read states");
    check(!before.allDisabled(), "not all disabled yet");

    run(dir, sw.disableScript());
    PackageSwitch.State off = sw.parse(run(dir, sw.readScript()));
    check(off.allDisabled(), "all installed packages disabled");
    check(off.ours.size() == 1 && off.ours.contains("a.one"), "only the package Ember disabled is recorded: " + off.ours);
    run(dir, sw.disableScript());
    check(sw.parse(run(dir, sw.readScript())).ours.size() == 1, "disabling twice records once");

    run(dir, sw.enableScript(false));
    PackageSwitch.State back = sw.parse(run(dir, sw.readScript()));
    check(back.states.get("a.one").equals("enabled"), "Ember's package re-enabled");
    check(back.states.get("a.two").equals("disabled"), "user's own disable left alone");
    check(back.ours.isEmpty(), "record cleared");

    run(dir, sw.enableScript(true));
    check(sw.parse(run(dir, sw.readScript())).states.get("a.two").equals("enabled"), "explicit allow restores all");
    System.out.println("PASS: package switch records only its own disables and re-enables accordingly");
  }
}
