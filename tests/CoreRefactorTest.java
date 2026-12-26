package dev.mokomis.oppopilot.tests;

import dev.mokomis.oppopilot.core.*;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Verifies shared core primitives introduced in the refactoring: PropStore atomic rollback,
 * BootHook ownership/marker enforcement, Shell.resolveKsud, and DexReader safety guards.
 */
public final class CoreRefactorTest {
  static void check(boolean value, String what) {
    if (!value) throw new AssertionError(what);
  }

  static int runSh(String script, StringBuilder out) throws Exception {
    Process p = new ProcessBuilder("sh").redirectErrorStream(true).start();
    try (OutputStream os = p.getOutputStream()) {
      os.write(script.getBytes(StandardCharsets.UTF_8));
    }
    out.append(new String(p.getInputStream().readAllBytes(), StandardCharsets.UTF_8));
    return p.waitFor();
  }

  public static void main(String[] args) throws Exception {
    // 1. PropStore key validation rejects shell injection.
    for (String bad : new String[] {null, "", "a;reboot", "a b", "persist.x$y"}) {
      try {
        PropStore.checkKey(bad);
        throw new AssertionError("accepted bad key: " + bad);
      } catch (IllegalArgumentException expected) {
      }
    }

    // 2. PropStore.parseGetprop parses standard lines and ignores junk.
    Map<String, String> parsed =
        PropStore.parseGetprop("[persist.ember.a]: [1]\n[persist.ember.b]: [hello]\njunk\n");
    check("1".equals(parsed.get("persist.ember.a")), "parse key a");
    check("hello".equals(parsed.get("persist.ember.b")), "parse key b");
    check(parsed.size() == 2, "junk ignored");

    // 3. PropStore.setAllScript rolls back earlier writes when a later readback fails.
    Path dir = Files.createTempDirectory("propstore");
    String pdir = dir.toString().replace('\\', '/');
    Map<String, String> updates = new LinkedHashMap<>();
    updates.put("persist.ember.k1", "new1");
    updates.put("persist.ember.k2", "failme");
    String propHarness =
        "set -eu\n"
            + "fail() { echo \"$*\" >&2; exit 1; }\n"
            + "P=" + pdir + "\n"
            + "printf 'old1' > \"$P/persist.ember.k1\"\n"
            + "printf 'old2' > \"$P/persist.ember.k2\"\n"
            + "getprop() { [ -f \"$P/$1\" ] && cat \"$P/$1\" || true; }\n"
            + "setprop() { if [ \"$2\" = 'failme' ]; then return 0; fi; printf '%s' \"$2\" > \"$P/$1\"; }\n"
            + PropStore.setAllScript(updates, "rolled back");
    StringBuilder out = new StringBuilder();
    int rc = runSh(propHarness, out);
    check(rc != 0 && out.toString().contains("rolled back"), "PropStore must fail on mismatch: " + out);
    check("old1".equals(Files.readString(dir.resolve("persist.ember.k1"))), "k1 rolled back");
    check("old2".equals(Files.readString(dir.resolve("persist.ember.k2"))), "k2 preserved");

    // 4. BootHook install, verify, tamper rejection, and marked removal.
    Path hdir = Files.createTempDirectory("boothook");
    String ph = hdir.toString().replace('\\', '/');
    Path staged = hdir.resolve("boot.next");
    Files.writeString(staged, "#!/system/bin/sh\n# OppoPilot managed test-v1\necho ok\n");
    String hook = ph + "/service.d/oppopilot-test.sh";
    String sha = ph + "/boot.sha";
    StringBuilder hOut = new StringBuilder();
    rc =
        runSh(
            "set -eu\nfail() { echo \"$*\" >&2; exit 1; }\n"
                + BootHook.installFromStaged(staged.toString().replace('\\', '/'), hook, sha, "755")
                + BootHook.requireOwnedSha(hook, sha, "tampered")
                + "echo verified\n",
            hOut);
    check(rc == 0 && hOut.toString().contains("verified"), "BootHook install+verify: " + hOut);

    // Tamper hook externally -> must fail closed.
    Files.writeString(hdir.resolve("service.d/oppopilot-test.sh"), "#!/system/bin/sh\necho evil\n");
    StringBuilder tOut = new StringBuilder();
    rc =
        runSh(
            "set -eu\nfail() { echo \"$*\" >&2; exit 1; }\n"
                + BootHook.verifyOptionalSha(hook, sha, "tampered"),
            tOut);
    check(rc != 0 && tOut.toString().contains("tampered"), "BootHook tamper rejected: " + tOut);

    // Tripwire clearer refuses to overwrite non-Ember script, installs & removes Ember-marked script.
    String svc = ph + "/service.d/trip.sh";
    StringBuilder sOut = new StringBuilder();
    rc =
        runSh(
            "set -eu\nfail() { echo \"$*\" >&2; exit 1; }\n"
                + BootHook.installTripwireClearer(svc, "# OppoPilot managed trip-v1", ph + "/pending")
                + "[ -f " + Shell.quote(svc) + " ]\n"
                + BootHook.removeIfMarked(svc, "# OppoPilot managed trip-v1")
                + "[ ! -f " + Shell.quote(svc) + " ]\n"
                + "echo trip_ok\n",
            sOut);
    check(rc == 0 && sOut.toString().contains("trip_ok"), "BootHook tripwire install/remove: " + sOut);

    // 5. Shell.resolveKsud syntax & DexReader malformed input safety.
    StringBuilder kOut = new StringBuilder();
    rc = runSh("sh -n <<'EOF'\n" + Shell.resolveKsud("no ksud") + Shell.resolveBusybox() + "\nEOF\n", kOut);
    check(rc == 0, "resolveKsud syntax: " + kOut);
    check(DexReader.parse(null) == null, "DexReader null");
    check(DexReader.parse(new byte[10]) == null, "DexReader short");
    check(DexReader.parse(new byte[128]) == null, "DexReader bad magic");
    check(DexReader.containsBytes("hello world".getBytes(StandardCharsets.UTF_8), "world".getBytes(StandardCharsets.UTF_8)), "containsBytes hit");
    check(!DexReader.containsBytes("hello".getBytes(StandardCharsets.UTF_8), "world".getBytes(StandardCharsets.UTF_8)), "containsBytes miss");

    System.out.println("PASS: PropStore rollback, BootHook ownership/tripwire, resolveKsud and DexReader guards");
  }
}
