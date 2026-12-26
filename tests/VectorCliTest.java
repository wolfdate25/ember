package dev.mokomis.oppopilot.tests;

import dev.mokomis.oppopilot.core.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** JVM tests for shared VectorCli parsing, caching/invalidation, and scope script generation. */
public final class VectorCliTest {
  static void check(boolean cond, String msg) {
    if (!cond) throw new AssertionError(msg);
  }

  public static void main(String[] args) throws Exception {
    // 1. Parse full snapshot.
    String sample =
        "@@present\nyes\n"
            + "@@modules\n{\"data\":[{\"PACKAGE\":\"dev.mokomis.oppopilot\",\"UID\":101,\"STATUS\":\"enabled\"}],\"success\":true}\n"
            + "@@scope\n{\"data\":[{\"APP_PACKAGE\":\"system\",\"USER_ID\":0},{\"APP_PACKAGE\":\"com.heytap.themestore\",\"USER_ID\":0}],\"success\":true}\n"
            + "@@log\n01-01 00:00:01 I VectorContext: Per-app refresh policy hook installed\n"
            + "01-01 00:00:02 I VectorContext: ThemeStore: ready in system (2 hooks)\n"
            + "01-01 00:00:03 I VectorContext: ThemeStore: ready (6 hooks)\n";
    VectorCli.Snapshot snap = VectorCli.parseSnapshot(sample);
    check(snap.daemonPresent, "daemon present");
    check("enabled".equals(snap.emberModule()), "ember enabled");
    check("absent".equals(snap.moduleState("com.other.mod")), "unknown module is absent");
    check(Boolean.TRUE.equals(snap.inScope("system")), "system in scope");
    check(Boolean.TRUE.equals(snap.inScope("com.heytap.themestore")), "themestore in scope");
    check(Boolean.FALSE.equals(snap.inScope("com.netflix.mediaclient")), "netflix not in scope");
    check(snap.hasLog("ThemeStore: ready ("), "app hook log found");
    check(snap.tailLogContaining("ThemeStore:", 1).size() == 1, "tail capped");

    // 2. Non-success JSON must yield null (never empty map).
    VectorCli.Snapshot err =
        VectorCli.parseSnapshot("@@present\nyes\n@@modules\n{\"success\":false}\n@@scope\nerr\n");
    check(err.modules == null && err.emberModule() == null, "failed modules json is null");
    check(err.scope == null && err.inScope("system") == null, "failed scope json is null");

    // 3. Snapshot prefetch caches per RootExecutor and invalidate() forces re-read.
    int[] calls = {0};
    RootExecutor fake =
        new RootExecutor(
            () ->
                new Process() {
                  {
                    calls[0]++;
                  }
                  private final ByteArrayOutputStream in = new ByteArrayOutputStream();

                  public OutputStream getOutputStream() {
                    return in;
                  }

                  public InputStream getInputStream() {
                    return new ByteArrayInputStream(sample.getBytes(StandardCharsets.UTF_8));
                  }

                  public InputStream getErrorStream() {
                    return new ByteArrayInputStream(new byte[0]);
                  }

                  public int waitFor() {
                    return 0;
                  }

                  public boolean waitFor(long t, java.util.concurrent.TimeUnit u) {
                    return true;
                  }

                  public int exitValue() {
                    return 0;
                  }

                  public void destroy() {}
                });

    check(VectorCli.cached(fake) == null, "initially uncached");
    VectorCli.Snapshot s1 = VectorCli.prefetch(fake);
    VectorCli.Snapshot s2 = VectorCli.prefetch(fake);
    check(s1 == s2 && calls[0] == 1, "second prefetch reused cache");
    check(VectorCli.cached(fake) == s1, "cached() returns active snapshot");
    VectorCli.invalidate(fake);
    check(VectorCli.cached(fake) == null, "invalidate clears cache");
    VectorCli.prefetch(fake);
    check(calls[0] == 2, "prefetch after invalidate ran again");

    // 4. Scope script validation & sh -n syntax check.
    try {
      VectorCli.addScopeScript("bad;rm -rf /");
      throw new AssertionError("injection not refused");
    } catch (IllegalArgumentException expected) {
    }
    RootExecutor syntax =
        new RootExecutor(() -> new ProcessBuilder("sh", "-n").redirectErrorStream(true).start());
    syntax.run(
        Shell.guard()
            + VectorCli.SHELL_HELPER
            + VectorCli.addScopeScript("system", "com.heytap.themestore"));
    syntax.run(
        Shell.guard()
            + VectorCli.SHELL_HELPER
            + VectorCli.syncInstalledScopesScript());
    String glScript = VectorCli.syncInstalledScopesScript(Firmware.Variant.GLOBAL);
    check(glScript.contains("system/0") && glScript.contains("com.netflix.mediaclient"), "global scopes include system and netflix");
    check(!glScript.contains("com.heytap.themestore") && !glScript.contains("com.android.launcher"), "global scopes omit CN-only packages");
    syntax.run(Shell.guard() + VectorCli.SHELL_HELPER + glScript);

    System.out.println("PASS: VectorCli snapshot parsing, caching, invalidation and scope script");
  }
}
