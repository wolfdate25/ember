package dev.mokomis.oppopilot.stylus;

import dev.mokomis.oppopilot.core.*;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.*;

/** JVM unit tests for StylusSettings, TouchScenePolicy and StylusRepository. */
public final class StylusTest {
  private static final String SAMPLE_XML =
      "<filter-conf>\r\n"
          + "    <version>2026092001</version>\r\n"
          + "    <device name=\"default\">\r\n"
          + "        <default>\r\n"
          + "            <command name=\"pen_sensitive_level\" value=\"mod para_effect pen_sensitive_level:255\"/>\r\n"
          + "        </default>\r\n"
          + "        <packages>\r\n"
          + "            <pkg_list>\r\n"
          + "                <item name=\"com.coloros.note\" />\r\n"
          + "            </pkg_list>\r\n"
          + "            <default>\r\n"
          + "                <command name=\"set_package_type\" value=\"mod para_effect set_package_type:40960\"/>\r\n"
          + "                <command name=\"pen_sensitive_level\" value=\"mod para_effect pen_sensitive_level:3\"/>\r\n"
          + "            </default>\r\n"
          + "        </packages>\r\n"
          + "    </device>\r\n"
          + "</filter-conf>\r\n";

  static void check(boolean cond, String msg) {
    if (!cond) throw new AssertionError(msg);
  }

  public static void main(String[] args) throws Exception {
    // 1. StylusSettings pure rules
    check(
        StylusSettings.packagePropertyFor("com.adsk.sketchbook")
            .equals("persist.ember.stylus.p.6141bc3b"),
        "package property hash");
    check(StylusSettings.isUahBoostEnabled("1"), "uah 1 enabled");
    check(!StylusSettings.isUahBoostEnabled("0"), "uah 0 disabled");
    check(!StylusSettings.isUahBoostEnabled(""), "uah empty disabled");
    check(!StylusSettings.isUahBoostEnabled(null), "uah null disabled");

    // 2. TouchScenePolicy round-trip and preservation
    TouchScenePolicy p0 = new TouchScenePolicy(SAMPLE_XML);
    check(p0.managedPackages().isEmpty(), "stock has no managed packages");
    check(!p0.hasEmberBlock(), "stock has no Ember block");

    String withOne = p0.change("com.adsk.sketchbook", true);
    TouchScenePolicy p1 = new TouchScenePolicy(withOne);
    check(p1.hasEmberBlock(), "Ember block inserted");
    check(p1.hasManaged("com.adsk.sketchbook"), "sketchbook present");
    check(withOne.contains("set_package_type:40960"), "40960 command present");
    check(withOne.contains("pen_sensitive_level:3"), "sensitive 3 command present");
    check(withOne.indexOf("EMBER_STYLUS_END") < withOne.lastIndexOf("</device>"), "before </device>");

    // Adding duplicate is idempotent; adding second preserves first
    String withTwo = p1.change("com.adsk.sketchbook", true);
    withTwo = new TouchScenePolicy(withTwo).change("com.getupnote.android", true);
    TouchScenePolicy p2 = new TouchScenePolicy(withTwo);
    check(p2.managedPackages().size() == 2, "two packages managed");
    check(p2.hasManaged("com.adsk.sketchbook"), "sketchbook still present");
    check(p2.hasManaged("com.getupnote.android"), "upnote present");

    // Removing one keeps the other; removing last restores byte-for-byte original XML
    String afterRemoveOne = p2.change("com.adsk.sketchbook", false);
    TouchScenePolicy p3 = new TouchScenePolicy(afterRemoveOne);
    check(p3.managedPackages().size() == 1 && p3.hasManaged("com.getupnote.android"), "only upnote left");

    String backToStock = p3.change("com.getupnote.android", false);
    check(backToStock.equals(SAMPLE_XML), "removing last restores exact original XML");

    // Refusals
    refused(() -> p0.change("com.coloros.note", true), "stock note refused");
    refused(() -> p0.change("bad;rm -rf /", true), "shell injection pkg refused");
    refusedIO(() -> new TouchScenePolicy("<broken/>"), "invalid XML refused");
    refusedIO(
        () -> new TouchScenePolicy(SAMPLE_XML.replace("</device>", "<!-- EMBER_STYLUS_BEGIN --></device>")),
        "unclosed marker refused");

    // 3. StylusRepository load / setPackage / global state / restore with fake RootExecutor
    List<java.io.ByteArrayOutputStream> scripts = new ArrayList<>();
    String b64Stock = Base64.getEncoder().encodeToString(SAMPLE_XML.getBytes(StandardCharsets.UTF_8));
    String b64WithSketch = Base64.getEncoder().encodeToString(withOne.getBytes(StandardCharsets.UTF_8));
    String[] nextOut = {
      b64Stock + "\n",
      "ok\n",
      "uah=1\nbackup=1\nxml=1\n" + b64WithSketch + "\n",
      "ok\n",
      "ok\n",
      b64Stock + "\n"
    };
    int[] idx = {0};
    RootExecutor fake =
        new RootExecutor(
            () ->
                new Process() {
                  private final java.io.ByteArrayOutputStream in =
                      new java.io.ByteArrayOutputStream();
                  private final String response = nextOut[idx[0]++];
                  {
                    scripts.add(in);
                  }

                  @Override
                  public java.io.OutputStream getOutputStream() {
                    return in;
                  }

                  @Override
                  public java.io.InputStream getInputStream() {
                    return new java.io.ByteArrayInputStream(
                        response.getBytes(StandardCharsets.UTF_8));
                  }

                  @Override
                  public java.io.InputStream getErrorStream() {
                    return new java.io.ByteArrayInputStream(new byte[0]);
                  }

                  @Override
                  public int waitFor() {
                    return 0;
                  }

                  @Override
                  public boolean waitFor(long timeout, java.util.concurrent.TimeUnit unit) {
                    return true;
                  }

                  @Override
                  public int exitValue() {
                    return 0;
                  }

                  @Override
                  public void destroy() {}
                });

    StylusRepository repo = new StylusRepository(fake);
    repo.load();
    check(repo.status("com.adsk.sketchbook") == 0, "sketchbook initially off");
    check(repo.status("com.coloros.note") == -1, "stock note native/unavailable");

    repo.setPackage(
        "com.adsk.sketchbook",
        true,
        Arrays.asList("com.adsk.sketchbook", "com.getupnote.android"));
    check(repo.status("com.adsk.sketchbook") == 2, "sketchbook now enabled (both xml and prop)");
    String writeScript = scripts.get(1).toString(StandardCharsets.UTF_8);
    check(
        writeScript.contains("setprop 'persist.ember.stylus.p.6141bc3b' '1'"),
        "prop set in script");
    check(writeScript.contains("com.oplus.gesture"), "gesture service restarted");
    check(writeScript.contains("chcon --reference"), "selinux context preserved");
    check(writeScript.contains("original.xml"), "backup written");

    StylusRepository.GlobalState gs = repo.readGlobalState();
    check(gs.uahBoost, "global uah boost true");
    check(gs.whitelistedCount == 1, "global whitelist count 1");
    check(gs.hasBackup && gs.touchXmlPresent, "backup and xml flags");

    repo.setUahBoost(true);
    check(
        scripts.get(3).toString(StandardCharsets.UTF_8).contains("setprop 'persist.ember.stylus.uah' '1'"),
        "uah setprop");

    repo.restoreStock();
    check(repo.status("com.adsk.sketchbook") == 0, "restored to off");
    check(scripts.get(4).toString(StandardCharsets.UTF_8).contains("original.xml"), "restore uses backup");

    System.out.println("StylusTest OK");
  }

  interface ThrowingRunnable {
    void run() throws Exception;
  }

  static void refused(ThrowingRunnable r, String what) {
    try {
      r.run();
    } catch (IllegalArgumentException expected) {
      return;
    } catch (Exception e) {
      throw new AssertionError("wrong exception for " + what + ": " + e);
    }
    throw new AssertionError("not refused: " + what);
  }

  static void refusedIO(ThrowingRunnable r, String what) {
    try {
      r.run();
    } catch (IOException expected) {
      return;
    } catch (Exception e) {
      throw new AssertionError("wrong exception for " + what + ": " + e);
    }
    throw new AssertionError("not refused: " + what);
  }
}
