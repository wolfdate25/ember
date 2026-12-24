package dev.mokomis.oppopilot.tests;

import dev.mokomis.oppopilot.core.*;

/** JVM tests for permanent vs temporary KernelSU root-mode parsing and Shell.fullReboot syntax. */
public final class RootModeTest {
  static void check(boolean cond, String msg) {
    if (!cond) throw new AssertionError(msg);
  }

  public static void main(String[] args) throws Exception {
    RootMode.Info perm =
        RootMode.parse(
            "version: 32680\nflags: 0x1\nuapi_version: 5\nlkm: true\nlate_load: false\nruntime_mode: lkm\n");
    check(perm.mode == RootMode.Mode.PERMANENT && perm.isPermanent() && !perm.isTemporary(), "permanent detected");
    check("lkm".equals(perm.runtimeMode), "runtime_mode parsed");
    check(perm.label().contains("Permanent KernelSU (lkm)"), "permanent label");

    RootMode.Info temp =
        RootMode.parse(
            "version: 32680\nlkm: true\nlate_load: true\nruntime_mode: lkm\n");
    check(temp.mode == RootMode.Mode.TEMPORARY && temp.isTemporary() && !temp.isPermanent(), "temporary detected");
    check(temp.label().contains("Temporary KernelSU"), "temporary label");

    for (String ambiguous : new String[] {null, "", "version: 32680\nlkm: true\n", "late_load: maybe"}) {
      RootMode.Info unk = RootMode.parse(ambiguous);
      check(unk.mode == RootMode.Mode.UNKNOWN && !unk.isPermanent(), "fails safe to UNKNOWN: " + ambiguous);
    }

    RootExecutor syntax =
        new RootExecutor(() -> new ProcessBuilder("sh", "-n").redirectErrorStream(true).start());
    syntax.run(Shell.fullReboot());

    System.out.println("PASS: RootMode permanent/temporary/unknown detection and fullReboot syntax");
  }
}
