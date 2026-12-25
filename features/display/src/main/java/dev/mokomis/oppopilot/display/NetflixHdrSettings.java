// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.display;

import java.util.*;

/**
 * Per-app device identity presets for Netflix HDR10 / Dolby Vision. Free of Android types so the
 * hook, repository and JVM tests share the exact same property name, preset IDs and validation.
 *
 * <p>Default is {@link #OFF} (no spoofing). Any unset or unrecognized value reads as {@link #OFF}.
 */
public final class NetflixHdrSettings {
  private NetflixHdrSettings() {}

  public static final String PROP = "persist.ember.display.netflix_hdr";
  public static final String HEVC_PROP = "persist.ember.display.netflix_hevc";
  public static final String NETFLIX_PACKAGE = "com.netflix.mediaclient";
  public static final String OFF = "off";

  public static final class Profile {
    public final String id;
    public final String label;
    public final String manufacturer;
    public final String brand;
    public final String model;
    public final String device;
    public final String product;
    public final String note;

    Profile(
        String id,
        String label,
        String manufacturer,
        String brand,
        String model,
        String device,
        String product,
        String note) {
      this.id = id;
      this.label = label;
      this.manufacturer = manufacturer;
      this.brand = brand;
      this.model = model;
      this.device = device;
      this.product = product;
      this.note = note;
    }
  }

  public static final List<Profile> PROFILES =
      Collections.unmodifiableList(
          Arrays.asList(
              new Profile(
                  "oppo_find_n3",
                  "OPPO Find N3",
                  "OPPO",
                  "OPPO",
                  "CPH2499",
                  "OP5958L1",
                  "CPH2499",
                  "Same brand (OPPO), Netflix Dolby Vision & HDR10 certified"),
              new Profile(
                  "lenovo_p12_pro",
                  "Lenovo Tab P12 Pro",
                  "LENOVO",
                  "Lenovo",
                  "Lenovo TB-Q706F",
                  "TB-Q706F",
                  "TB-Q706F",
                  "Netflix Dolby Vision & HDR10 certified tablet"),
              new Profile(
                  "galaxy_tab_s9_ultra",
                  "Galaxy Tab S9 Ultra",
                  "samsung",
                  "samsung",
                  "SM-X910",
                  "gts9uwifi",
                  "gts9uwifixx",
                  "Netflix HDR10 certified tablet"),
              new Profile(
                  "xiaomi_pad_6",
                  "Xiaomi Pad 6",
                  "Xiaomi",
                  "Xiaomi",
                  "23043RP34G",
                  "pipa",
                  "pipa_global",
                  "Global Dolby Vision & HDR10 tablet"),
              new Profile(
                  "oneplus_12",
                  "OnePlus 12",
                  "OnePlus",
                  "OnePlus",
                  "CPH2581",
                  "OP5929L1",
                  "CPH2581",
                  "OPLUS family, Netflix Dolby Vision & HDR10 certified"),
              new Profile(
                  "pixel_9_pro",
                  "Pixel 9 Pro",
                  "Google",
                  "google",
                  "Pixel 9 Pro",
                  "caiman",
                  "caiman",
                  "Netflix HDR10 certified")));

  private static final Map<String, Profile> BY_ID;

  static {
    Map<String, Profile> m = new LinkedHashMap<>();
    for (Profile p : PROFILES) m.put(p.id, p);
    BY_ID = Collections.unmodifiableMap(m);
  }

  /** Whether {@code id} may be written to {@link #PROP}. Call before any shell interpolation. */
  public static boolean valid(String id) {
    return OFF.equals(id) || (id != null && BY_ID.containsKey(id));
  }

  public static void check(String id) {
    if (!valid(id)) throw new IllegalArgumentException("Unsupported Netflix HDR preset: " + id);
  }

  /** Normalized preset ID from a raw property read: unset or unknown becomes {@link #OFF}. */
  public static String normalize(String raw) {
    if (raw == null) return OFF;
    String s = raw.trim();
    return BY_ID.containsKey(s) ? s : OFF;
  }

  /** Returns the active spoof profile for a raw property value, or {@code null} when off. */
  public static Profile profileFor(String raw) {
    String id = normalize(raw);
    return OFF.equals(id) ? null : BY_ID.get(id);
  }

  public static String labelFor(String raw) {
    Profile p = profileFor(raw);
    return p == null ? "Off (stock OPD2515)" : p.label;
  }

  /** Whether the optional Netflix HEVC hardware-codec override is enabled. Defaults to off. */
  public static boolean hevcEnabled(String raw) {
    if (raw == null) return false;
    String s = raw.trim();
    return "1".equals(s) || "true".equalsIgnoreCase(s);
  }
}
