package dev.mokomis.oppopilot.tests;

import dev.mokomis.oppopilot.core.Shell;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;

/** Shell.lockAfterBoot: waits for a live boot owner, clears a dead one's lock, gives up in time. */
public final class ShellLockTest {
  static void check(boolean value, String what) {
    if (!value) throw new AssertionError(what);
  }

  /** Runs lockAfterBoot against a temporary state folder; returns {exit code, output}. */
  static Object[] run(Path dir, String setup, int seconds) throws Exception {
    String posix = dir.toString().replace('\\', '/');
    String script =
        "fail() { echo \"$*\"; exit 1; }\n"
            + setup
            + Shell.lockAfterBoot("wifi", seconds).replace("/data/adb/oppopilot", posix)
            + "echo acquired\n";
    Process p = new ProcessBuilder("sh").redirectErrorStream(true).start();
    try (OutputStream os = p.getOutputStream()) {
      os.write(script.getBytes(StandardCharsets.UTF_8));
    }
    String out = new String(p.getInputStream().readAllBytes()).trim();
    return new Object[] {p.waitFor(), out};
  }

  public static void main(String[] args) throws Exception {
    Path a = Files.createTempDirectory("lock");
    String pa = a.toString().replace('\\', '/');
    String dead = "mkdir -p " + pa + "/wifi.lock; echo 999999 > " + pa + "/wifi.lock/boot-owner\n";
    Object[] r = run(a, dead, 5);
    check((int) r[0] == 0 && r[1].toString().endsWith("acquired"), "dead owner's lock cleared: " + r[1]);

    Path b = Files.createTempDirectory("lock");
    String pb = b.toString().replace('\\', '/');
    String finishing =
        "mkdir -p " + pb + "/wifi.lock\n"
            + "( sleep 2; rm -rf " + pb + "/wifi.lock ) >/dev/null 2>&1 & echo $! > " + pb + "/wifi.lock/boot-owner\n";
    long start = System.currentTimeMillis();
    r = run(b, finishing, 10);
    check((int) r[0] == 0 && r[1].toString().endsWith("acquired"), "waited for live owner: " + r[1]);
    check(System.currentTimeMillis() - start >= 1500, "actually waited");

    Path c = Files.createTempDirectory("lock");
    String pc = c.toString().replace('\\', '/');
    String stuck = "mkdir -p " + pc + "/wifi.lock\nsleep 5 >/dev/null 2>&1 & echo $! > " + pc + "/wifi.lock/boot-owner\n";
    r = run(c, stuck, 2);
    check((int) r[0] == 1 && r[1].toString().contains("still changing the driver"), "gives up: " + r[1]);
    check(Files.exists(c.resolve("wifi.lock/boot-owner")), "live owner's lock kept");

    Path d = Files.createTempDirectory("lock");
    String pd = d.toString().replace('\\', '/');
    r = run(d, "mkdir -p " + pd + "/wifi.lock\n", 2);
    check((int) r[0] == 1, "an app-held lock still refuses as before");
    System.out.println("PASS: boot-held Wi-Fi lock waits for its owner, clears a dead owner's, refuses an app-held one");
  }
}
