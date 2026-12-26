package dev.mokomis.oppopilot.tests;

import dev.mokomis.oppopilot.core.RootExecutor;
import dev.mokomis.oppopilot.core.Shell;
import java.io.IOException;

public final class RootExecutorTest {
  static void check(boolean value) {
    if (!value) throw new AssertionError();
  }

  public static void main(String[] args) throws Exception {
    RootExecutor root =
        new RootExecutor(() -> new ProcessBuilder("sh").redirectErrorStream(true).start());
    String hostile = "literal ' $HOME $(touch /tmp/oppopilot-must-not-exist) `id`";
    check(root.run("printf '%s' " + Shell.quote(hostile)).equals(hostile));
    String data = "x".repeat(400000);
    check(root.run("cat <<'EOF_DATA'\n" + data + "\nEOF_DATA").equals(data));
    try {
      root.run("echo 'specific preflight error'; exit 3\n" + data);
      throw new AssertionError();
    } catch (IOException e) {
      check(e.getMessage().contains("specific preflight error"));
    }
    long start = System.nanoTime();
    try {
      // Pure-shell infinite loop avoids orphaned child sleep.exe holding stdout open on Windows MSYS2.
      root.run("while :; do :; done", 1);
      throw new AssertionError();
    } catch (IOException e) {
      check(e.getMessage().contains("timed out"));
    }
    check((System.nanoTime() - start) / 1e9 < 5);
    System.out.println(
        "PASS: shell quoting, large stdin, early-exit diagnostics, bounded process timeout");
  }
}
