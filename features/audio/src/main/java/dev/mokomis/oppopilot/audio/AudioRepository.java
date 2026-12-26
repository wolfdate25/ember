// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.audio;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.Base64;

public final class AudioRepository {
  private final dev.mokomis.oppopilot.core.RootExecutor root;

  public AudioRepository(dev.mokomis.oppopilot.core.RootExecutor root) {
    this.root = root;
  }

  static final String STOCK = "/system_ext/etc/Multimedia_Daemon_List.xml",
      DEST = "/data/oplus/multimedia/Multimedia_Daemon_Online_List.xml",
      STATE = "/data/oplus/multimedia/opd2515-audio-manager";
  String stock, current, stockHash, currentHash;

  private String run(String script) throws Exception {
    return root.run(script);
  }

  static String hash(String value) throws Exception {
    StringBuilder s = new StringBuilder();
    for (byte b :
        MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)))
      s.append(String.format("%02x", b & 255));
    return s.toString();
  }

  static String guards() {
    return dev.mokomis.oppopilot.core.Shell.guard()
        + "S="
        + STOCK
        + "\nD="
        + DEST
        + "\nR="
        + STATE
        + "\n[ ! -L \"$D\" ] && [ ! -L \"$R\" ]\n";
  }

  public void load() throws Exception {
    String s =
        run(
            guards()
                + "[ -f \"$S\" ]\n"
                + "base64 \"$S\" | tr -d '\\n"
                + "'\n"
                + "echo\n"
                + "if [ -f \"$D\" ]; then base64 \"$D\" | tr -d '\\n"
                + "'; else printf ABSENT; fi\n"
                + "echo\n");
    String[] lines = s.split("\\n");
    if (lines.length != 2) throw new IOException("Unexpected root response");
    stock = new String(Base64.getMimeDecoder().decode(lines[0]), StandardCharsets.UTF_8);
    current =
        lines[1].equals("ABSENT")
            ? null
            : new String(Base64.getMimeDecoder().decode(lines[1]), StandardCharsets.UTF_8);
    stockHash = hash(stock);
    currentHash = current == null ? "ABSENT" : hash(current);
    new Policy(stock);
    if (current != null) new Policy(current);
  }

  String check() {
    return "[ \"$(sha256sum \"$S\" | cut -d' ' -f1)\" = '"
        + stockHash
        + "' ] || { echo 'Stock policy changed; reload'; exit 1; }\n"
        + "actual=ABSENT\n"
        + "if [ -f \"$D\" ]; then actual=$(sha256sum \"$D\" | cut -d' ' -f1); fi\n"
        + "[ \"$actual\" = '"
        + currentHash
        + "' ] || { echo 'Override changed; reload'; exit 1; }\n"
        + "if [ -d \"$R\" ]; then\n"
        + " [ -f \"$R/ready\" ] || { echo 'Incomplete transaction; backup requires recovery'; exit"
        + " 1; }\n"
        + " [ \"$(cat \"$R/expected\")\" = \"$actual\" ] || { echo 'Another tool changed the"
        + " override; refusing overwrite'; exit 1; }\n"
        + " [ \"$(cat \"$R/stock-hash\")\" = '"
        + stockHash
        + "' ] || { echo 'Firmware policy changed; manual review required'; exit 1; }\nfi\n";
  }

  public void restoreOriginal() throws Exception {
    String encoded =
        run(
            guards()
                + "[ -f \"$R/original.xml\" ] || { echo 'No pre-manager override backup; use"
                + " Restore Stock'; exit 1; }\n"
                + "base64 \"$R/original.xml\" | tr -d '\\n"
                + "'\n");
    String xml = new String(Base64.getMimeDecoder().decode(encoded), StandardCharsets.UTF_8);
    new Policy(xml);
    write(xml, false);
  }

  public int eligibility(String pkg) throws Exception {
    return new Policy(current == null ? stock : current).eligibility(pkg);
  }

  public String description() {
    return current == null
        ? "Stock policy"
        : "Online override loaded; other selections are preserved";
  }

  public void set(String pkg, boolean enabled) throws Exception {
    if (stock == null) throw new IOException("Load audio policy first");
    write(
        new Policy(current == null ? stock : current)
            .change(pkg, enabled, new Policy(stock).version()),
        false);
  }

  public void restoreStock() throws Exception {
    write(null, true);
  }

  void write(String xml, boolean restore) throws Exception {
    String encoded =
        xml == null ? "" : Base64.getEncoder().encodeToString(xml.getBytes(StandardCharsets.UTF_8));
    String script =
        guards()
            + "L=$D.manager-lock\n"
            + "mkdir \"$L\" || { echo 'Another operation or interrupted lock exists'; exit 1; }\n"
            + "trap 'rm -rf \"$L\"' EXIT\n"
            + check()
            + "umask 077\n"
            + "if [ ! -d \"$R\" ]; then\n"
            + " mkdir \"$R\"\n"
            + " chown 0:0 \"$R\"\n"
            + " chmod 700 \"$R\"\n"
            + " if [ -f \"$D\" ]; then cp -p \"$D\" \"$R/original.xml\"; else touch"
            + " \"$R/original-absent\"; fi\n"
            + " printf '%s' '"
            + stockHash
            + "' > \"$R/stock-hash\"\n"
            + " printf '%s' \"$actual\" > \"$R/expected\"\n"
            + " touch \"$R/ready\"\n"
            + "fi\n"
            + (restore
                ? "[ -f \"$R/original-absent\" ] || { echo 'Existing override was present before"
                    + " manager; Restore Stock refused to preserve it'; exit 1; }\n"
                : "base64 -d > \"$L/new.xml\" <<'POLICY_BASE64'\n"
                    + encoded
                    + "\nPOLICY_BASE64\n[ \"$(sha256sum \"$L/new.xml\" | cut -d' ' -f1)\" = '"
                    + hash(xml)
                    + "' ]\n"
                    + "chown 1000:1000 \"$L/new.xml\"\n"
                    + "chmod 0644 \"$L/new.xml\"\n"
                    + "chcon u:object_r:oplus_multimedia_file:s0 \"$L/new.xml\"\n"
                    + "[ \"$(stat -c '%u:%g:%a' \"$L/new.xml\")\" = 1000:1000:644 ]\n"
                    + "ls -Z \"$L/new.xml\" | grep -q 'u:object_r:oplus_multimedia_file:s0'\n")
            + "if [ -f \"$D\" ]; then cp -p \"$D\" \"$L/previous.xml\"; chcon"
            + " u:object_r:oplus_multimedia_file:s0 \"$L/previous.xml\"; fi\n"
            + "cp \"$R/expected\" \"$L/previous-hash\"\n"
            + "rm \"$R/ready\"\n"
            + "committed=0\n"
            + "rollback() {\n"
            + " if [ \"$committed\" = 0 ]; then\n"
            + "  if [ -f \"$L/previous.xml\" ]; then mv -f \"$L/previous.xml\" \"$D\"; else rm -f"
            + " \"$D\"; fi\n"
            + "  cp \"$L/previous-hash\" \"$R/expected\" && touch \"$R/ready\"\n"
            + "  kill $(pidof audioserver) 2>/dev/null || true\n"
            + " fi\n"
            + " rm -rf \"$L\"\n"
            + "}\n"
            + "trap rollback EXIT\n"
            + (restore
                ? "rm -f \"$D\"\nprintf ABSENT > \"$R/expected\"\n"
                : "mv -f \"$L/new.xml\" \"$D\"\nprintf '%s' '"
                    + hash(xml)
                    + "' > \"$R/expected\"\n")
            + "oldpid=$(pidof audioserver || true)\n"
            + "count=0\n"
            + "while [ -z \"$oldpid\" ]; do\n"
            + " sleep 1\n"
            + " oldpid=$(pidof audioserver || true)\n"
            + " count=$((count + 1))\n"
            + " [ \"$count\" -lt 15 ] || { echo 'Audio service unavailable; rolling back'; exit 1;"
            + " }\n"
            + "done\n"
            + "kill $oldpid || { echo 'Could not restart audioserver'; exit 1; }\n"
            + "count=0\n"
            + "while :; do\n"
            + " sleep 1\n"
            + " newpid=$(pidof audioserver || true)\n"
            + " if [ -n \"$newpid\" ] && [ \"$newpid\" != \"$oldpid\" ]; then break; fi\n"
            + " count=$((count + 1))\n"
            + " [ \"$count\" -lt 15 ] || { echo 'Audio restart timed out; rolling back'; exit 1;"
            + " }\n"
            + "done\n"
            + "touch \"$R/ready\"\n"
            + "committed=1\n"
            + "echo 'Saved. Audio service restarted. MMAP eligibility requires reboot.'\n";
    run(script);
    load();
  }
}
