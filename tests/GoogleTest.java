package dev.mokomis.oppopilot.google;

import dev.mokomis.oppopilot.core.*;
import java.util.*;

/**
 * Google integration settings and status: values the hooks would act on, refusal before root, the
 * ColorCTS import, the hook-status rules, and that every generated root script parses.
 */
public final class GoogleTest {
  static void check(boolean value, String what) {
    if (!value) throw new AssertionError(what);
  }

  static void refused(Runnable r, String what) {
    try {
      r.run();
    } catch (IllegalArgumentException expected) {
      return;
    }
    throw new AssertionError("not refused: " + what);
  }

  /** A root executor that only syntax-checks each script with `sh -n`. */
  static RootExecutor syntaxOnly() {
    return new RootExecutor(
        () -> {
          ProcessBuilder pb = new ProcessBuilder("sh", "-n");
          pb.redirectErrorStream(true);
          return pb.start();
        });
  }

  public static void main(String[] args) throws Exception {
    // Hooks never act on a value Ember didn't write: unset, garbage or out of range is default.
    check(GoogleSettings.value(GoogleSettings.CTS, null) == 0, "CTS defaults off");
    check(GoogleSettings.value(GoogleSettings.CORNER_ASSIST, null) == 0, "CORNER_ASSIST defaults off");
    check(GoogleSettings.value(GoogleSettings.CTS, "") == 0, "empty is off");
    check(GoogleSettings.value(GoogleSettings.CTS, "2") == 0, "2 is not a switch value");
    check(GoogleSettings.value(GoogleSettings.HOTWORD, "1;reboot") == 0, "malformed is off");
    check(!GoogleSettings.KEYS.contains(GoogleSettings.PREFIX + "haptic"), "no vibration setting");
    check(GoogleSettings.value(GoogleSettings.HOLD, "100") == 0, "hold below range is stock");
    check(GoogleSettings.value(GoogleSettings.HOLD, "400") == 400, "hold in range");
    check(GoogleSettings.value(GoogleSettings.DELAY, "99999") == 250, "delay out of range");

    // Refused before any shell interpolation.
    GoogleRepository neverRoot =
        new GoogleRepository(
            new RootExecutor(
                () -> {
                  throw new AssertionError("root must not run");
                }));
    refused(() -> GoogleSettings.check(GoogleSettings.CTS, 5), "switch value 5");
    refused(() -> GoogleSettings.check("persist.ember.google.x; reboot", 1), "unknown key");
    for (Object[] bad : new Object[][] {{GoogleSettings.HOLD, 3000}, {GoogleSettings.DELAY, -1}}) {
      try {
        neverRoot.set((String) bad[0], (Integer) bad[1]);
        throw new AssertionError("set accepted " + bad[1]);
      } catch (IllegalArgumentException expected) {
      }
    }

    // getprop parsing ignores other properties and look-alikes.
    Map<String, String> raw =
        GoogleSettings.parseGetprop(
            "[persist.ember.google.cts]: [1]\n[persist.ember.google.hold]: [400]\n"
                + "[persist.ember.googleX.cts]: [1]\n[persist.ember.google.unknown]: [1]\n"
                + "[persist.opdrr.abc]: [4]");
    check(raw.size() == 2 && "1".equals(raw.get(GoogleSettings.CTS)), "getprop parse");

    // ColorCTS import: its defaults for anything unsaved, its values otherwise, junk dropped.
    Map<String, Integer> imported =
        GoogleSettings.fromColorCts(
            "<map>\n<int name=\"trigger_delay_ms\" value=\"0\" />\n"
                + "<int name=\"hold_duration_ms\" value=\"400\" />\n"
                + "<boolean name=\"vibration_enabled\" value=\"false\" />\n"
                + "<boolean name=\"hey_google_enabled\" value=\"maybe\" />\n"
                + "<int name=\"protect_google_apps\" value=\"0\" />\n</map>");
    check(imported.get(GoogleSettings.DELAY) == 0, "delay imported");
    check(imported.get(GoogleSettings.HOLD) == 400, "hold imported");
    check(imported.size() == GoogleSettings.KEYS.size(), "ColorCTS vibration is not imported");
    check(imported.get(GoogleSettings.HOTWORD) == 1, "malformed boolean keeps ColorCTS default");
    check(imported.get(GoogleSettings.GUARD) == 1, "wrong type keeps ColorCTS default");
    check(imported.get(GoogleSettings.CTS) == 1, "gesture on (ColorCTS had no off switch)");
    check(
        GoogleSettings.fromColorCts("<int name=\"hold_duration_ms\" value=\"9000\" />")
                .get(GoogleSettings.HOLD)
            == 0,
        "out-of-range hold falls back to stock");

    // Hook status.
    String vectorOk =
        "@@modules\n{\"data\":[{\"PACKAGE\":\"dev.mokomis.oppopilot\",\"UID\":1,\"STATUS\":\"enabled\"},"
            + "{\"PACKAGE\":\"com.parallelc.coloroscts\",\"UID\":2,\"STATUS\":\"%s\"}],\"success\":true}\n"
            + "@@scope\n{\"data\":[%s],\"success\":true}\n";
    String fullScope =
        "{\"APP_PACKAGE\":\"system\",\"USER_ID\":0},{\"APP_PACKAGE\":\"com.android.systemui\",\"USER_ID\":0},"
            + "{\"APP_PACKAGE\":\"com.android.launcher\",\"USER_ID\":0},"
            + "{\"APP_PACKAGE\":\"com.google.android.googlequicksearchbox\",\"USER_ID\":0}";
    GoogleRepository.Status conflict =
        GoogleRepository.parse(String.format(vectorOk, "enabled", fullScope));
    check(
        GoogleRepository.hookStatus(conflict).state == CheckResult.State.MISSING,
        "ColorCTS enabled is a conflict");
    GoogleRepository.Status narrow =
        GoogleRepository.parse(String.format(vectorOk, "disabled", "{\"APP_PACKAGE\":\"system\",\"USER_ID\":0}"));
    check(narrow.missingScope().size() == 3, "missing scope listed");
    check(GoogleRepository.hookStatus(narrow).state == CheckResult.State.MISSING, "narrow scope");
    GoogleRepository.Status offReady =
        GoogleRepository.parse(
            "@@log\nGoogle integrations ready in system\n" + String.format(vectorOk, "disabled", fullScope));
    check(
        GoogleRepository.hookStatus(offReady).state == CheckResult.State.MET,
        "with Circle to Search off only system_server must load");
    GoogleRepository.Status ctsNotLoaded =
        GoogleRepository.parse(
            "@@props\n[persist.ember.google.cts]: [1]\n@@log\nGoogle integrations ready in system\n"
                + String.format(vectorOk, "disabled", fullScope));
    check(
        GoogleRepository.hookStatus(ctsNotLoaded).state == CheckResult.State.UNKNOWN,
        "Circle to Search on but SystemUI/launcher not loaded is not MET");
    GoogleRepository.Status cornerNotLoaded =
        GoogleRepository.parse(
            "@@props\n[persist.ember.google.cornerassist]: [1]\n@@log\nGoogle integrations ready in system\n"
                + String.format(vectorOk, "disabled", fullScope));
    check(
        GoogleRepository.hookStatus(cornerNotLoaded).state == CheckResult.State.UNKNOWN,
        "Corner assist on but SystemUI/launcher not loaded is not MET");
    GoogleRepository.Status noVector = GoogleRepository.parse("@@modules\nerror\n@@scope\n");
    check(
        GoogleRepository.hookStatus(noVector).state == CheckResult.State.UNKNOWN,
        "failed Vector listing is unknown, not missing");
    check(noVector.untouched(), "nothing written yet");
    GoogleRepository.Status micts =
        GoogleRepository.parse(
            "@@modules\n{\"data\":[{\"PACKAGE\":\"com.parallelc.micts\",\"UID\":3,\"STATUS\":\"enabled\"}],\"success\":true}\n");
    check(micts.conflict() && micts.vectorNeedsSetup(), "MiCTS enabled is a conflict");
    GoogleRepository.Status roleOnly =
        GoogleRepository.parse("@@assistant\ncom.google.android.googlequicksearchbox/x\n@@role\ncom.heytap.speechassist\n");
    check(!roleOnly.googleAssistantDefault(), "assistant setting alone isn't enough without the role");

    // Every generated root script parses.
    GoogleRepository syntax = new GoogleRepository(syntaxOnly());
    for (String key : GoogleSettings.KEYS) {
      syntax.set(key, GoogleSettings.isSwitch(key) ? 1 : 300);
      if (GoogleSettings.isSwitch(key)) syntax.set(key, 0);
    }
    syntax.setAll(imported);
    syntax.resetAll();
    syntax.makeGoogleAssistant();
    syntax.allowScreenContext();
    syntax.enableGoogleApp();
    syntax.setUpVector();
    syntax.read();
    String soft = Shell.softReboot("Use KernelSU.");
    syntaxOnly().run(soft);
    check(!soft.matches("(?s).*\\breboot\\s*(\\n|$).*"), "no plain reboot command");
    check(
        soft.contains("exec \"$KSUD\" soft-reboot") && soft.contains("/data/adb/ksud"),
        "soft reboot only");
    check(soft.contains("pidof vectord"), "cleans up stale vectord via pidof before soft reboot");
    check(!soft.contains("pkill -9 -f"), "never uses pkill -f inside sh -c (would match itself)");
    check(soft.contains("ASH_STANDALONE=1"), "emulates soft reboot under BusyBox standalone when ksud UAPI mismatches");
    check(soft.contains("persist.sys.boot_monitor.mode normal"), "resets ColorOS boot_monitor pms_restore mode");
    check(soft.contains("sys.system_server.start_count 0"), "resets BootProtector start_count");
    check(soft.contains("stop boot_monitor_service"), "restarts boot_monitor_service to clear in-memory loop counter");
    check(soft.contains("/data/adb/emulated-soft-reboot.d/oppopilot-boot-monitor.sh"), "installs emulated-soft-reboot.d hook for direct KernelSU soft reboots");
    check(soft.contains("/apex/com.android.art/bin/dex2oat64"), "unmounts stale Vector dex2oat bind mounts before soft reboot");
    System.out.println("GoogleTest passed");
  }
}
