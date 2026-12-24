// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.core;

/**
 * The one firmware rule every gate uses: the setup checklist, {@link Shell#guard()}, the audio
 * guard and the refresh hook. Each ColorOS major release is only accepted on the Android release
 * it ships with, so a mismatched pair (for example a partial OTA) is refused.
 *
 * <p>Boot helpers under {@code assets/} are plain shell and repeat this table; keep them in sync.
 */
public final class Firmware {
  private Firmware() {}

  public static final String MODEL = "OPD2515";

  /**
   * Supported pairs: {Android SDK level, ColorOS major}. Only ColorOS 17 on Android 17: the Wi-Fi
   * driver patch, the hooks and the thermal command were made and tested on that firmware alone.
   */
  private static final int[][] SUPPORTED = {{37, 17}};

  /** Short human description of what is supported. */
  public static final String SUPPORTED_TEXT = "ColorOS 17 on Android 17";

  /**
   * Tested firmware builds and kernels. Every fix runs on any ColorOS 17 build; the custom Wi-Fi
   * driver is derived per build from the tablet's own driver (see WifiDriverPatch) and skipped if
   * its shape has changed. Other builds are otherwise untested.
   */
  public static final String TESTED_BUILD = "OPD2515_17.0.0.103(CN01)";

  public static final String TESTED_KERNEL = "6.12.69-android16-6-g242e1a07f878-ab15865446-4k";

  private static final String[][] TESTED_BUILDS = {
    {TESTED_BUILD, TESTED_KERNEL},
    {"OPD2515_17.0.1.201(CN01)", "6.12.69-android16-6-g5fd39602326e-ab16372235-4k"},
  };

  /** Comma-separated display IDs of tested builds. */
  public static String testedBuildsText() {
    StringBuilder sb = new StringBuilder();
    for (int i = 0; i < TESTED_BUILDS.length; i++) {
      if (i > 0) sb.append(", ");
      sb.append(TESTED_BUILDS[i][0]);
    }
    return sb.toString();
  }

  /** Whether the running build ({@code ro.build.display.id}) and kernel match a tested pair. */
  public static boolean testedBuild(String build, String kernel) {
    for (String[] pair : TESTED_BUILDS) {
      if (pair[0].equals(build) && pair[1].equals(kernel)) return true;
    }
    return false;
  }

  /** ColorOS major version from {@code ro.build.version.oplusrom} ("V17.0.0" → 17), or -1. */
  public static int colorOsMajor(String rom) {
    if (rom == null) return -1;
    java.util.regex.Matcher m =
        java.util.regex.Pattern.compile("V?(\\d{1,3})(\\..*)?").matcher(rom.trim());
    return m.matches() ? Integer.parseInt(m.group(1)) : -1;
  }

  /** Whether this Android SDK level and ColorOS version string form a supported pair. */
  public static boolean supported(int sdk, String rom) {
    int major = colorOsMajor(rom);
    for (int[] pair : SUPPORTED) if (pair[0] == sdk && pair[1] == major) return true;
    return false;
  }

  /** Whether this Android SDK level appears in any supported pair. */
  public static boolean supportedSdk(int sdk) {
    for (int[] pair : SUPPORTED) if (pair[0] == sdk) return true;
    return false;
  }

  /**
   * Shell test that succeeds only on a supported SDK/ColorOS pair. Usable as {@code
   * <test> || fail '...'}. Reads the same two properties as {@link #supported}.
   */
  public static String shellTest() {
    StringBuilder patterns = new StringBuilder();
    for (int[] pair : SUPPORTED) {
      String s = pair[0] + ":", c = String.valueOf(pair[1]);
      if (patterns.length() > 0) patterns.append(" | ");
      patterns
          .append(s).append('V').append(c).append(" | ")
          .append(s).append('V').append(c).append(".* | ")
          .append(s).append(c).append(" | ")
          .append(s).append(c).append(".*");
    }
    return "case \"$(getprop ro.build.version.sdk):$(getprop ro.build.version.oplusrom)\" in "
        + patterns
        + ") true ;; *) false ;; esac";
  }
}
