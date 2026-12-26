// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.core;

import java.util.*;

/**
 * Shared root-shell primitives for reading and atomically writing Android system properties with
 * readback verification and automatic rollback on failure.
 */
public final class PropStore {
  private PropStore() {}

  /** Ensures a system property key contains only safe characters before shell interpolation. */
  public static String checkKey(String key) {
    if (key == null || !key.matches("[A-Za-z0-9._-]+"))
      throw new IllegalArgumentException("Invalid property key: " + key);
    return key;
  }

  /** Shell snippet that prints all {@code getprop} entries whose key starts with {@code prefix}. */
  public static String readPrefixScript(String prefix) {
    checkKey(prefix);
    return "getprop | grep '^\\[" + prefix.replace(".", "\\.") + "' || true\n";
  }

  /** Parses {@code getprop} output lines of the form {@code [key]: [value]}. */
  public static Map<String, String> parseGetprop(String out) {
    Map<String, String> result = new LinkedHashMap<>();
    if (out == null) return result;
    for (String rawLine : out.split("\n")) {
      String line = rawLine.trim();
      int end = line.indexOf(']');
      int valStart = line.lastIndexOf('[');
      if (line.startsWith("[") && end > 1 && valStart > end && line.endsWith("]")) {
        String key = line.substring(1, end);
        String val = line.substring(valStart + 1, line.length() - 1).trim();
        result.put(key, val);
      }
    }
    return result;
  }

  /**
   * Shell snippet that writes one property, reads it back, and restores the previous value before
   * failing if the readback differs.
   */
  public static String setScript(String key, String value, String failMsg) {
    checkKey(key);
    String val = value == null ? "" : value;
    String qk = Shell.quote(key);
    String qv = Shell.quote(val);
    return "_old=$(getprop "
        + qk
        + ")\nsetprop "
        + qk
        + " "
        + qv
        + "\n[ \"$(getprop "
        + qk
        + ")\" = "
        + qv
        + " ] || { setprop "
        + qk
        + " \"$_old\"; fail "
        + Shell.quote(failMsg)
        + "; }\n";
  }

  /**
   * Shell snippet that writes multiple properties in order, verifying each readback and rolling
   * every key back to its prior value if any write fails.
   */
  public static String setAllScript(Map<String, String> values, String failMsg) {
    if (values == null || values.isEmpty()) return "";
    StringBuilder script = new StringBuilder();
    StringBuilder undo = new StringBuilder();
    int idx = 0;
    for (Map.Entry<String, String> e : values.entrySet()) {
      String qk = Shell.quote(checkKey(e.getKey()));
      String var = "_pold_" + idx++;
      script.append(var).append("=$(getprop ").append(qk).append(")\n");
      undo.append("setprop ").append(qk).append(" \"$").append(var).append("\"; ");
    }
    script.append("_undo_props() { ").append(undo).append("}\n");
    for (Map.Entry<String, String> e : values.entrySet()) {
      String qk = Shell.quote(e.getKey());
      String qv = Shell.quote(e.getValue() == null ? "" : e.getValue());
      script
          .append("setprop ")
          .append(qk)
          .append(' ')
          .append(qv)
          .append("\n[ \"$(getprop ")
          .append(qk)
          .append(")\" = ")
          .append(qv)
          .append(" ] || { _undo_props; fail ")
          .append(Shell.quote(failMsg))
          .append("; }\n");
    }
    return script.toString();
  }

  /** Clears every key in {@code keys} to empty string with full rollback on any failure. */
  public static String clearAllScript(Collection<String> keys, String failMsg) {
    Map<String, String> empty = new LinkedHashMap<>();
    for (String k : keys) empty.put(k, "");
    return setAllScript(empty, failMsg);
  }
}
