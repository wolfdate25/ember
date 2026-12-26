// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.core;

/**
 * Shared root-shell primitives for installing, verifying ownership of, and removing KernelSU
 * {@code post-fs-data.d} / {@code service.d} boot hooks. Every check fails closed when a hook
 * path is symlinked or modified outside Ember.
 */
public final class BootHook {
  private BootHook() {}

  /**
   * Fails closed if {@code hookPath} is a symlink or exists without matching {@code shaPath}.
   * Allows {@code hookPath} to be absent (e.g. before first enable or during idempotent disable).
   */
  public static String verifyOptionalSha(String hookPath, String shaPath, String failMsg) {
    String qh = Shell.quote(hookPath);
    String qs = Shell.quote(shaPath);
    return "[ ! -L "
        + qh
        + " ] || fail "
        + Shell.quote("Unsafe boot hook symlink: " + hookPath)
        + "\nif [ -e "
        + qh
        + " ]; then [ -f "
        + qs
        + " ] && [ \"$(sha256sum "
        + qh
        + " | cut -d' ' -f1)\" = \"$(cat "
        + qs
        + ")\" ] || fail "
        + Shell.quote(failMsg)
        + "; fi\n";
  }

  /** Requires {@code hookPath} to exist as a regular file whose SHA-256 matches {@code shaPath}. */
  public static String requireOwnedSha(String hookPath, String shaPath, String failMsg) {
    String qh = Shell.quote(hookPath);
    String qs = Shell.quote(shaPath);
    return "[ -f "
        + qh
        + " ] && [ ! -L "
        + qh
        + " ] && [ -f "
        + qs
        + " ] && [ \"$(sha256sum "
        + qh
        + " | cut -d' ' -f1)\" = \"$(cat "
        + qs
        + ")\" ] || fail "
        + Shell.quote(failMsg)
        + "\n";
  }

  /**
   * Atomically moves {@code stagedPath} into {@code hookPath} with {@code mode} and records its
   * SHA-256 digest in {@code shaPath}. Ensures parent directory exists and is not a symlink.
   */
  public static String installFromStaged(
      String stagedPath, String hookPath, String shaPath, String mode) {
    if (!mode.matches("[0-7]{3,4}")) throw new IllegalArgumentException("Invalid mode: " + mode);
    String qst = Shell.quote(stagedPath);
    String qh = Shell.quote(hookPath);
    String qs = Shell.quote(shaPath);
    return "_hd=$(dirname "
        + qh
        + ")\n[ ! -L \"$_hd\" ] && [ ! -L "
        + qh
        + " ] || fail 'Unsafe boot hook directory'\n"
        + "mkdir -p \"$_hd\"\nchmod 755 \"$_hd\"\n"
        + "chmod "
        + mode
        + " "
        + qst
        + "\nmv -f "
        + qst
        + " "
        + qh
        + "\nsha256sum "
        + qh
        + " | cut -d' ' -f1 > "
        + qs
        + "\n";
  }

  /**
   * Installs a bounded {@code service.d} tripwire clearer that removes {@code pendingPath} 10s
   * after {@code sys.boot_completed=1}. Refuses to overwrite non-Ember scripts (checks {@code
   * marker} in the first 3 lines).
   */
  public static String installTripwireClearer(
      String servicePath, String marker, String pendingPath) {
    String qsv = Shell.quote(servicePath);
    String qm = Shell.quote(marker);
    String qp = Shell.quote(pendingPath);
    return "_sd=$(dirname "
        + qsv
        + ")\n[ ! -L \"$_sd\" ] && [ ! -L "
        + qsv
        + " ] || fail 'Unsafe service.d path'\n"
        + "mkdir -p \"$_sd\"\nchmod 755 \"$_sd\"\n"
        + "if [ ! -f "
        + qsv
        + " ] || head -n 3 "
        + qsv
        + " | grep -qF "
        + qm
        + "; then\n"
        + " cat > "
        + qsv
        + ".next <<'OPPOPILOT_TRIPWIRE_SVC'\n"
        + "#!/system/bin/sh\n"
        + marker
        + "\n"
        + "P="
        + qp
        + "\n"
        + "[ -f \"$P\" ] || exit 0\n"
        + "i=0\n"
        + "while [ \"$i\" -lt 120 ]; do\n"
        + " [ \"$(getprop sys.boot_completed 2>/dev/null || true)\" = 1 ] && break\n"
        + " sleep 2\n"
        + " i=$((i + 1))\n"
        + "done\n"
        + "if [ \"$(getprop sys.boot_completed 2>/dev/null || true)\" = 1 ]; then\n"
        + " sleep 10\n"
        + " rm -f \"$P\"\n"
        + "fi\n"
        + "OPPOPILOT_TRIPWIRE_SVC\n"
        + " chmod 755 "
        + qsv
        + ".next\n"
        + " mv -f "
        + qsv
        + ".next "
        + qsv
        + "\n"
        + "else\n"
        + " fail 'Refusing to overwrite non-Ember service hook'\n"
        + "fi\n";
  }

  /** Removes {@code hookPath} only if it is a non-symlink regular file tagged with {@code marker}. */
  public static String removeIfMarked(String hookPath, String marker) {
    String qh = Shell.quote(hookPath);
    String qm = Shell.quote(marker);
    return "if [ -f "
        + qh
        + " ] && [ ! -L "
        + qh
        + " ] && head -n 3 "
        + qh
        + " | grep -qF "
        + qm
        + "; then rm -f "
        + qh
        + "; fi\n";
  }
}
