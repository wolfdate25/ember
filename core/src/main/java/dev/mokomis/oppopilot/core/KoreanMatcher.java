// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.core;

import java.util.Locale;

/**
 * Fast Korean + English matcher with Hangul Choseong (initial consonant) extraction and relevance
 * scoring. Pure Java so it can be shared by Apps and Quick Search and verified directly on the JVM.
 */
public final class KoreanMatcher {
  private KoreanMatcher() {}

  private static final char[] CHOSEONG = {
    'ㄱ', 'ㄲ', 'ㄴ', 'ㄷ', 'ㄸ', 'ㄹ', 'ㅁ', 'ㅂ', 'ㅃ', 'ㅅ',
    'ㅆ', 'ㅇ', 'ㅈ', 'ㅉ', 'ㅊ', 'ㅋ', 'ㅌ', 'ㅍ', 'ㅎ'
  };

  private static final int HANGUL_BASE = 0xAC00;
  private static final int HANGUL_END = 0xD7A3;

  public static boolean isChoseong(char c) {
    return c >= 'ㄱ' && c <= 'ㅎ';
  }

  public static boolean isAllChoseong(String s) {
    if (s == null || s.isEmpty()) return false;
    boolean hasAny = false;
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (Character.isWhitespace(c)) continue;
      if (!isChoseong(c)) return false;
      hasAny = true;
    }
    return hasAny;
  }

  /** Extracts Hangul initial consonants while keeping non-Hangul chars lowercase. */
  public static String extractChoseong(String text) {
    if (text == null || text.isEmpty()) return "";
    StringBuilder sb = new StringBuilder(text.length());
    for (int i = 0; i < text.length(); i++) {
      char c = text.charAt(i);
      if (c >= HANGUL_BASE && c <= HANGUL_END) {
        int idx = (c - HANGUL_BASE) / (21 * 28);
        sb.append(CHOSEONG[idx]);
      } else {
        sb.append(Character.toLowerCase(c));
      }
    }
    return sb.toString();
  }

  /**
   * Returns a positive relevance score if {@code target} (or {@code secondary}, e.g. package name)
   * matches {@code query}, or 0 if no match. Higher is better.
   */
  public static int score(String query, String target, String secondary) {
    if (query == null) return 0;
    String q = query.trim().toLowerCase(Locale.ROOT);
    if (q.isEmpty()) return 0;

    int best = scoreText(q, target);
    if (secondary != null && !secondary.isEmpty()) {
      int sec = scoreText(q, secondary);
      if (sec > 0) best = Math.max(best, Math.max(10, sec - 35));
    }
    return best;
  }

  private static int scoreText(String q, String rawTarget) {
    if (rawTarget == null || rawTarget.isEmpty()) return 0;
    String t = rawTarget.toLowerCase(Locale.ROOT);
    if (t.equals(q)) return 100;
    if (t.startsWith(q)) return 90;

    int idx = t.indexOf(q);
    if (idx > 0) {
      char prev = t.charAt(idx - 1);
      if (prev == ' ' || prev == '.' || prev == '_' || prev == '-') return 80;
      return 65;
    }

    String qCompact = stripSpaces(q);
    String tCompact = stripSpaces(t);
    if (tCompact.startsWith(qCompact)) return 82;
    if (tCompact.contains(qCompact)) return 60;

    String choTarget = stripSpaces(extractChoseong(rawTarget));
    if (isAllChoseong(qCompact)) {
      if (choTarget.startsWith(qCompact)) return 85;
      if (choTarget.contains(qCompact)) return 70;
    } else if (matchesMixedPrefix(qCompact, tCompact)) {
      return 84;
    }
    return 0;
  }

  private static boolean matchesMixedPrefix(String q, String t) {
    if (q.length() > t.length()) return false;
    for (int i = 0; i < q.length(); i++) {
      char qc = q.charAt(i);
      char tc = t.charAt(i);
      if (qc == tc) continue;
      if (isChoseong(qc) && tc >= HANGUL_BASE && tc <= HANGUL_END) {
        char tcCho = CHOSEONG[(tc - HANGUL_BASE) / (21 * 28)];
        if (qc == tcCho) continue;
      }
      return false;
    }
    return true;
  }

  private static String stripSpaces(String s) {
    StringBuilder sb = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      if (!Character.isWhitespace(c)) sb.append(c);
    }
    return sb.toString();
  }
}
