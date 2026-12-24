package dev.mokomis.oppopilot.themestore;

import dev.mokomis.oppopilot.core.*;
import java.io.*;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;

/**
 * Theme Store settings, repository status/scripts, and structural DEX anchor tests.
 *
 * <p>With no arguments, runs all self-contained settings, repository and synthetic DEX fixture tests.
 * With a path argument (a directory of {@code classes*.dex} files or an {@code .apk}), also scans
 * that target and prints the resolved anchors.
 */
public final class ThemeStoreTest {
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

  static RootExecutor syntaxOnly() {
    return new RootExecutor(
        () -> {
          ProcessBuilder pb = new ProcessBuilder("sh", "-n");
          pb.redirectErrorStream(true);
          return pb.start();
        });
  }

  public static void main(String[] args) throws Exception {
    testSettingsAndRepository();
    testSyntheticDexHappyPathAndOpcodes();
    testUserInfoSourceFallback();
    testKeyCheckFallbackAndAmbiguity();
    testMalformedDexAndPrefilter();

    if (args.length > 0) {
      verifyExternalTarget(new File(args[0]));
    }
    System.out.println("ThemeStoreTest passed");
  }

  private static void testSettingsAndRepository() throws Exception {
    // Defaults and strict parsing.
    for (String key : ThemeStoreSettings.KEYS) {
      check(ThemeStoreSettings.value(key, null) == 0, key + " defaults off");
      check(ThemeStoreSettings.value(key, "") == 0, key + " empty is off");
      check(ThemeStoreSettings.value(key, "0") == 0, key + " 0 is off");
      check(ThemeStoreSettings.value(key, "1") == 1, key + " 1 is on");
      check(ThemeStoreSettings.value(key, "2") == 0, key + " 2 is off");
      check(ThemeStoreSettings.value(key, "true") == 0, key + " true is off");
      check(ThemeStoreSettings.value(key, "1;reboot") == 0, key + " malformed is off");
    }

    // Refusal before root execution.
    ThemeStoreRepository neverRoot =
        new ThemeStoreRepository(
            new RootExecutor(
                () -> {
                  throw new AssertionError("root must not run");
                }));
    refused(() -> ThemeStoreSettings.check(ThemeStoreSettings.REGION, 2), "value 2");
    refused(() -> ThemeStoreSettings.check(ThemeStoreSettings.LOCAL, -1), "value -1");
    refused(() -> ThemeStoreSettings.check("persist.ember.themestore.x;id", 1), "unknown key");
    try {
      neverRoot.set(ThemeStoreSettings.TRIAL, 9);
      throw new AssertionError("set accepted 9");
    } catch (IllegalArgumentException expected) {
    }

    // KeyInfo bypass codes: only -52 and -54.
    check(ThemeStoreSettings.isLocalKeyBypassCode(-52), "-52 bypasses");
    check(ThemeStoreSettings.isLocalKeyBypassCode(-54), "-54 bypasses");
    for (int code : new int[] {-56, -55, -51, -50, 0, 1}) {
      check(!ThemeStoreSettings.isLocalKeyBypassCode(code), code + " must not bypass");
    }

    // Trial expire broadcast actions: only the 5 *_TRIAL_EXPIRE actions.
    check(ThemeStoreSettings.TRIAL_EXPIRE_ACTIONS.size() == 5, "5 expire actions");
    for (String a : ThemeStoreSettings.TRIAL_EXPIRE_ACTIONS) {
      check(ThemeStoreSettings.isTrialExpireAction(a), a + " is trial expire");
    }
    for (String keep :
        new String[] {
          null,
          "",
          "com.nearme.themespace.action.CALL_ACTIVE",
          "com.nearme.themespace.action.RESOURCE_EXPIRE",
          "com.nearme.themespace.action.VIP_EXPIRE"
        }) {
      check(!ThemeStoreSettings.isTrialExpireAction(keep), keep + " must pass through");
    }

    // Installer UID rules for NO_UPDATE: allow root (0) and adb shell (2000), block others.
    check(!ThemeStoreSettings.shouldBlockInstallerUid(0), "root uid 0 allowed");
    check(!ThemeStoreSettings.shouldBlockInstallerUid(2000), "shell uid 2000 allowed");
    check(!ThemeStoreSettings.shouldBlockInstallerUid(100000), "user1 root allowed");
    check(!ThemeStoreSettings.shouldBlockInstallerUid(102000), "user1 shell allowed");
    for (int uid : new int[] {-1, 1000, 10082, 10349, 110349}) {
      check(ThemeStoreSettings.shouldBlockInstallerUid(uid), "uid " + uid + " blocked");
    }
    check(ThemeStoreSettings.isTargetPackage("com.heytap.themestore"), "target pkg matches");
    check(!ThemeStoreSettings.isTargetPackage("com.oplus.themestore"), "other pkg ignored");
    check(!ThemeStoreSettings.isTargetPackage(null), "null pkg ignored");

    // getprop parsing ignores unrelated and look-alike keys.
    Map<String, String> raw =
        ThemeStoreSettings.parseGetprop(
            "[persist.ember.themestore.region]: [1]\n"
                + "[persist.ember.themestore.local]: [0]\n"
                + "[persist.ember.themestore.noupdate]: [1]\n"
                + "[persist.ember.themestoreX.trial]: [1]\n"
                + "[persist.ember.themestore.unknown]: [1]\n"
                + "[persist.ember.google.cts]: [1]");
    check(
        raw.size() == 3
            && "1".equals(raw.get(ThemeStoreSettings.REGION))
            && "1".equals(raw.get(ThemeStoreSettings.NO_UPDATE)),
        "getprop parse");

    // Repository status & hookStatus rules.
    String vectorTemplate =
        "@@app\n%s\n"
            + "@@modules\n{\"data\":[{\"PACKAGE\":\"dev.mokomis.oppopilot\",\"UID\":1,\"STATUS\":\"%s\"}],\"success\":true}\n"
            + "@@scope\n{\"data\":[%s],\"success\":true}\n";
    String tsScope = "{\"APP_PACKAGE\":\"com.heytap.themestore\",\"USER_ID\":0}";

    ThemeStoreRepository.Status absent =
        ThemeStoreRepository.parse(String.format(vectorTemplate, "absent", "enabled", tsScope));
    check(ThemeStoreRepository.hookStatus(absent).state == CheckResult.State.MISSING, "app absent");

    ThemeStoreRepository.Status disabled =
        ThemeStoreRepository.parse(String.format(vectorTemplate, "disabled", "enabled", tsScope));
    check(
        ThemeStoreRepository.hookStatus(disabled).state == CheckResult.State.MISSING,
        "app disabled");

    ThemeStoreRepository.Status moduleOff =
        ThemeStoreRepository.parse(String.format(vectorTemplate, "enabled", "disabled", tsScope));
    check(
        ThemeStoreRepository.hookStatus(moduleOff).state == CheckResult.State.MISSING,
        "Ember off in Vector");

    ThemeStoreRepository.Status noScope =
        ThemeStoreRepository.parse(
            String.format(
                vectorTemplate, "enabled", "enabled", "{\"APP_PACKAGE\":\"system\",\"USER_ID\":0}"));
    check(
        ThemeStoreRepository.hookStatus(noScope).state == CheckResult.State.MISSING,
        "Theme Store missing from scope");
    check(noScope.vectorNeedsSetup(), "missing scope needs setup");

    ThemeStoreRepository.Status scopeOnlyAllOff =
        ThemeStoreRepository.parse(String.format(vectorTemplate, "enabled", "enabled", tsScope));
    check(
        ThemeStoreRepository.hookStatus(scopeOnlyAllOff).state == CheckResult.State.MET,
        "scope set with all switches off is MET");

    ThemeStoreRepository.Status switchOnNoLog =
        ThemeStoreRepository.parse(
            "@@props\n[persist.ember.themestore.local]: [1]\n"
                + String.format(vectorTemplate, "enabled", "enabled", tsScope));
    check(
        ThemeStoreRepository.hookStatus(switchOnNoLog).state == CheckResult.State.UNKNOWN,
        "switch on without hook log is UNKNOWN");

    ThemeStoreRepository.Status sysOnlyNoAppLog =
        ThemeStoreRepository.parse(
            "@@props\n[persist.ember.themestore.local]: [1]\n"
                + "@@log\n01-01 00:00:00 I VectorContext: ThemeStore: ready in system (2 hooks: createSessionInternal, createInstallingSession)\n"
                + String.format(vectorTemplate, "enabled", "enabled", tsScope));
    check(sysOnlyNoAppLog.systemHookReadyLogged(), "system hook ready detected");
    check(!sysOnlyNoAppLog.appHookReadyLogged(), "system log alone must not mark app hook ready");
    check(
        ThemeStoreRepository.hookStatus(sysOnlyNoAppLog).state == CheckResult.State.UNKNOWN,
        "system log alone does not make Theme Store app hook status MET");

    ThemeStoreRepository.Status ready =
        ThemeStoreRepository.parse(
            "@@props\n[persist.ember.themestore.local]: [1]\n"
                + "@@log\n01-01 00:00:00 I VectorContext: ThemeStore: ready in system (2 hooks: createSessionInternal, createInstallingSession)\n"
                + "01-01 00:01:00 I VectorContext: ThemeStore: ready (1 hooks: keyCheck(l); dex 1/14)\n"
                + String.format(vectorTemplate, "enabled", "enabled", tsScope));
    check(ready.appHookReadyLogged() && ready.systemHookReadyLogged(), "both app and system ready");
    check(
        ThemeStoreRepository.hookStatus(ready).state == CheckResult.State.MET,
        "ready log makes status MET");
    check(ready.lastAppHookLine().startsWith("ThemeStore: ready ("), "lastAppHookLine extracted");
    check(ready.lastHookLine.startsWith("ThemeStore: ready"), "lastHookLine extracted");

    ThemeStoreRepository.Status vectorErr =
        ThemeStoreRepository.parse("@@app\nenabled\n@@modules\nerror\n@@scope\n");
    check(
        ThemeStoreRepository.hookStatus(vectorErr).state == CheckResult.State.UNKNOWN,
        "unreadable Vector is UNKNOWN");

    // Generated root scripts pass sh -n.
    ThemeStoreRepository syntax = new ThemeStoreRepository(syntaxOnly());
    for (String key : ThemeStoreSettings.KEYS) {
      syntax.set(key, 1);
      syntax.set(key, 0);
    }
    syntax.resetAll();
    syntax.setUpVector();
    syntax.read();
  }

  private static void testSyntheticDexHappyPathAndOpcodes() {
    DexBuilder b = new DexBuilder();
    int mGetCountry =
        b.method(
            ThemeAnchors.AC_ACCOUNT_INFO_DESC,
            "getCountry",
            new String[0],
            ThemeAnchors.STRING_DESC);
    int mDevUtil =
        b.method(
            ThemeAnchors.DEVICE_UTIL_KT_DESC,
            "x", // renamed from b() to prove method name isn't hardcoded
            new String[0],
            ThemeAnchors.STRING_DESC);
    int mEqualsIc =
        b.method(
            ThemeAnchors.STRING_DESC,
            "equalsIgnoreCase",
            new String[] {ThemeAnchors.STRING_DESC},
            "Z");

    // startTrial with 4-unit invoke-polymorphic (0xfa) and 2-unit const-method-handle (0xfe)
    // immediately before const-string to verify the corrected opcode length table.
    b.addMethod(
        "Lxq/q;",
        "TrialAlarmManager.java",
        "t",
        new String[] {ThemeAnchors.CONTEXT_DESC},
        "V",
        b.code(
            b.op4(0xfa),
            b.op2(0xfe),
            b.constString(ThemeAnchors.STR_START_TRIAL),
            b.retVoid()));
    // checkTrial with const-string/jumbo (0x1b).
    b.addMethod(
        "Lxq/q;",
        "TrialAlarmManager.java",
        "e",
        new String[] {ThemeAnchors.CONTEXT_DESC, "J"},
        "V",
        b.code(b.constStringJumbo(ThemeAnchors.STR_CHECK_TRIAL), b.retVoid()));

    // keyCheck inner (l), outer (k), and alt (m).
    b.addMethod(
        "Lxm/e;",
        "CoreResourceUtil.java",
        "l",
        new String[] {
          ThemeAnchors.STRING_DESC,
          ThemeAnchors.DESC_INFO_DESC,
          "Lcom/nearme/themespace/pay/model/KeyInfo$Ciphertext;",
          "Z"
        },
        "I",
        b.code(
            b.constString(ThemeAnchors.STR_KEY_INNER_1),
            b.constString(ThemeAnchors.STR_KEY_INNER_2),
            b.retVoid()));
    b.addMethod(
        "Lxm/e;",
        "CoreResourceUtil.java",
        "k",
        new String[] {
          ThemeAnchors.STRING_DESC,
          ThemeAnchors.CONTEXT_DESC,
          ThemeAnchors.DESC_INFO_DESC,
          "I"
        },
        "I",
        b.code(b.constString(ThemeAnchors.STR_KEY_OUTER), b.retVoid()));
    b.addMethod(
        "Lxm/e;",
        "CoreResourceUtil.java",
        "m",
        new String[] {
          ThemeAnchors.STRING_DESC,
          ThemeAnchors.CONTEXT_DESC,
          ThemeAnchors.DESC_INFO_DESC,
          "I"
        },
        "I",
        b.code(
            b.constString(ThemeAnchors.STR_KEY_ALT_1),
            b.constString(ThemeAnchors.STR_KEY_ALT_2),
            b.retVoid()));

    // expireReceiver.
    b.addMethod(
        "Lcom/nearme/themespace/trial/ThemeTrialExpireReceiver;",
        "ThemeTrialExpireReceiver.java",
        "onReceive",
        new String[] {ThemeAnchors.CONTEXT_DESC, ThemeAnchors.INTENT_DESC},
        "V",
        b.code(b.constString(ThemeAnchors.STR_EXPIRE_RECEIVER), b.retVoid()));

    // UserInfoManager: U (target), Y (decoy with ", is us: "), B (target), s (decoy without DeviceUtilKt).
    b.addMethod(
        ThemeAnchors.USER_INFO_MANAGER_DESC,
        ThemeAnchors.USER_INFO_MANAGER_SRC,
        "U",
        new String[0],
        "Z",
        b.code(
            b.constString(ThemeAnchors.STR_NO_ACCT_SIM),
            b.constString(ThemeAnchors.STR_NOT_SIM),
            b.retVoid()));
    b.addMethod(
        ThemeAnchors.USER_INFO_MANAGER_DESC,
        ThemeAnchors.USER_INFO_MANAGER_SRC,
        "Y",
        new String[0],
        "Z",
        b.code(
            b.constString(ThemeAnchors.STR_NO_ACCT_SIM),
            b.constString(ThemeAnchors.STR_NOT_SIM),
            b.constString(ThemeAnchors.STR_IS_US),
            b.retVoid()));
    b.addMethod(
        ThemeAnchors.USER_INFO_MANAGER_DESC,
        ThemeAnchors.USER_INFO_MANAGER_SRC,
        "B",
        new String[0],
        ThemeAnchors.STRING_DESC,
        b.code(b.invoke(0x6e, mGetCountry), b.invoke(0x71, mDevUtil), b.retVoid()));
    b.addMethod(
        ThemeAnchors.USER_INFO_MANAGER_DESC,
        ThemeAnchors.USER_INFO_MANAGER_SRC,
        "s",
        new String[0],
        ThemeAnchors.STRING_DESC,
        b.code(b.invoke(0x6e, mGetCountry), b.retVoid()));

    // isNotChinaUser.
    b.addMethod(
        "Lzd/a;",
        "AccountService.java",
        "I",
        new String[0],
        "Z",
        b.code(
            b.constString(ThemeAnchors.STR_CN),
            b.invoke(0x6e, mGetCountry),
            b.invoke(0x6e, mEqualsIc),
            b.retVoid()));

    // In-app update suppression targets (UpgradeSDK + GooglePlayUpdateManager).
    b.addMethod(
        "Lcom/heytap/upgrade/UpgradeSDK;",
        "UpgradeSDK.java",
        "checkUpgrade",
        new String[] {"Lcom/heytap/upgrade/a;"},
        "V",
        b.code(
            b.constString(ThemeAnchors.STR_UPG_CHECK_1),
            b.constString(ThemeAnchors.STR_UPG_CHECK_2),
            b.retVoid()));
    b.addMethod(
        "Lcom/heytap/upgrade/UpgradeSDK;",
        "UpgradeSDK.java",
        "startDownload",
        new String[] {"Lcom/heytap/upgrade/b;"},
        "Z",
        b.code(
            b.constString(ThemeAnchors.STR_UPG_DL_1),
            b.constString(ThemeAnchors.STR_UPG_DL_2),
            b.retVoid()));
    b.addMethod(
        "Lcom/heytap/upgrade/UpgradeSDK;",
        "UpgradeSDK.java",
        "install",
        new String[] {"Lcom/heytap/upgrade/f;"},
        "V",
        b.code(
            b.constString(ThemeAnchors.STR_UPG_INSTALL_1),
            b.constString(ThemeAnchors.STR_UPG_INSTALL_2),
            b.retVoid()));
    b.addMethod(
        "Lcom/heytap/themestore/GooglePlayUpdateManager;",
        "GooglePlayUpdateManager.kt",
        "f",
        new String[] {"Las/j;"},
        "V",
        b.code(
            b.constString(ThemeAnchors.STR_GP_TAG),
            b.constString(ThemeAnchors.STR_GP_CHECK_1),
            b.constString(ThemeAnchors.STR_GP_CHECK_2),
            b.retVoid()));
    b.addMethod(
        "Lcom/heytap/themestore/GooglePlayUpdateManager;",
        "GooglePlayUpdateManager.kt",
        "m",
        new String[] {"Landroid/app/Activity;", "Las/k;"},
        "Z",
        b.code(
            b.constString(ThemeAnchors.STR_GP_TAG),
            b.constString(ThemeAnchors.STR_GP_START),
            b.retVoid()));

    byte[] dex = b.build();
    ThemeAnchors.Result r = ThemeAnchors.scan(Collections.singletonList(dex), true, true, true, true);
    check(r.startTrial != null && r.startTrial.name.equals("t"), "startTrial after 0xfa/0xfe");
    check(r.checkTrial != null && r.checkTrial.name.equals("e"), "checkTrial via jumbo");
    check(r.expireReceiver != null && r.expireReceiver.name.equals("onReceive"), "expireReceiver");
    check(
        r.keyCheckInner != null
            && r.keyCheckInner.name.equals("l")
            && r.keyCheckInnerDescIndex == 1,
        "keyCheckInner l() with descInfo index 1");
    check(
        r.keyCheckOuter != null
            && r.keyCheckOuter.name.equals("k")
            && r.keyCheckOuterDescIndex == 2,
        "keyCheckOuter k() with descInfo index 2");
    check(
        r.keyCheckAlt != null
            && r.keyCheckAlt.name.equals("m")
            && r.keyCheckAltDescIndex == 2,
        "keyCheckAlt m() with descInfo index 2");
    check(r.isChinaUser != null && r.isChinaUser.name.equals("U"), "isChinaUser excludes Y()");
    check(r.getCountry != null && r.getCountry.name.equals("B"), "getCountry excludes s()");
    check(r.isNotChinaUser != null && r.isNotChinaUser.name.equals("I"), "isNotChinaUser");
    check(r.upgradeCheck != null && r.upgradeCheck.name.equals("checkUpgrade"), "upgradeCheck");
    check(
        r.upgradeDownload != null && r.upgradeDownload.name.equals("startDownload"),
        "upgradeDownload");
    check(r.upgradeInstall != null && r.upgradeInstall.name.equals("install"), "upgradeInstall");
    check(r.playUpdateCheck != null && r.playUpdateCheck.name.equals("f"), "playUpdateCheck");
    check(r.playUpdateStart != null && r.playUpdateStart.name.equals("m"), "playUpdateStart");
  }

  private static void testUserInfoSourceFallback() {
    DexBuilder b = new DexBuilder();
    int mGetCountry =
        b.method(
            ThemeAnchors.AC_ACCOUNT_INFO_DESC,
            "getCountry",
            new String[0],
            ThemeAnchors.STRING_DESC);
    int mDevUtil =
        b.method(
            ThemeAnchors.DEVICE_UTIL_KT_DESC,
            "b",
            new String[0],
            ThemeAnchors.STRING_DESC);

    // Decoy top-level class sharing UserInfoManager.kt (like p3 in v17.11.21) without isLogin.
    b.addMethod(
        "Lcom/nearme/themespace/p3;",
        ThemeAnchors.USER_INFO_MANAGER_SRC,
        "a",
        new String[0],
        "Z",
        b.code(b.retVoid()));
    // Inner class sharing UserInfoManager.kt must be ignored.
    b.addMethod(
        "Lcom/nearme/themespace/z9$a;",
        ThemeAnchors.USER_INFO_MANAGER_SRC,
        "W",
        new String[0],
        "Z",
        b.code(b.constString(ThemeAnchors.STR_IS_LOGIN), b.retVoid()));
    // Renamed UserInfoManager top-level class identified by source file + "isLogin ".
    b.addMethod(
        "Lcom/nearme/themespace/z9;",
        ThemeAnchors.USER_INFO_MANAGER_SRC,
        "W",
        new String[0],
        "Z",
        b.code(b.constString(ThemeAnchors.STR_IS_LOGIN), b.retVoid()));
    b.addMethod(
        "Lcom/nearme/themespace/z9;",
        ThemeAnchors.USER_INFO_MANAGER_SRC,
        "U",
        new String[0],
        "Z",
        b.code(
            b.constString(ThemeAnchors.STR_NO_ACCT_SIM),
            b.constString(ThemeAnchors.STR_NOT_SIM),
            b.retVoid()));
    b.addMethod(
        "Lcom/nearme/themespace/z9;",
        ThemeAnchors.USER_INFO_MANAGER_SRC,
        "B",
        new String[0],
        ThemeAnchors.STRING_DESC,
        b.code(b.invoke(0x6e, mGetCountry), b.invoke(0x71, mDevUtil), b.retVoid()));

    ThemeAnchors.Result r =
        ThemeAnchors.scan(Collections.singletonList(b.build()), true, false, false);
    check(
        r.isChinaUser != null
            && "Lcom/nearme/themespace/z9;".equals(r.isChinaUser.owner)
            && "U".equals(r.isChinaUser.name),
        "UserInfoManager.kt fallback resolves isChinaUser");
    check(
        r.getCountry != null
            && "Lcom/nearme/themespace/z9;".equals(r.getCountry.owner)
            && "B".equals(r.getCountry.name),
        "UserInfoManager.kt fallback resolves getCountry");
  }

  private static void testKeyCheckFallbackAndAmbiguity() {
    // 1. Inner l() absent -> falls back to outer k() with DescriptionInfo at index 2.
    DexBuilder outerOnly = new DexBuilder();
    outerOnly.addMethod(
        "Lxm/e;",
        "CoreResourceUtil.java",
        "k",
        new String[] {
          ThemeAnchors.STRING_DESC,
          ThemeAnchors.CONTEXT_DESC,
          ThemeAnchors.DESC_INFO_DESC,
          "I"
        },
        "I",
        outerOnly.code(outerOnly.constString(ThemeAnchors.STR_KEY_OUTER), outerOnly.retVoid()));
    ThemeAnchors.Result fb =
        ThemeAnchors.scan(Collections.singletonList(outerOnly.build()), false, true, false);
    check(
        fb.keyCheckInner == null
            && fb.keyCheckOuter != null
            && fb.keyCheckOuter.name.equals("k")
            && fb.keyCheckOuterDescIndex == 2,
        "outer k() resolves independently with descInfo index 2 when inner l() is absent");

    // 2. Ambiguity across two DEX files -> fail-safe null.
    DexBuilder d1 = new DexBuilder();
    d1.addMethod(
        "Lxq/q;",
        "TrialAlarmManager.java",
        "t",
        new String[0],
        "V",
        d1.code(d1.constString(ThemeAnchors.STR_START_TRIAL), d1.retVoid()));
    DexBuilder d2 = new DexBuilder();
    d2.addMethod(
        "Lxq/r;",
        "Other.java",
        "t2",
        new String[0],
        "V",
        d2.code(d2.constString(ThemeAnchors.STR_START_TRIAL), d2.retVoid()));
    ThemeAnchors.Result amb =
        ThemeAnchors.scan(Arrays.asList(d1.build(), d2.build()), false, false, true);
    check(amb.startTrial == null && amb.startTrialHits == 2, "ambiguous startTrial skipped");

    // 3. Ambiguous inner l() is skipped while unique outer k() still resolves independently.
    DexBuilder ambInner = new DexBuilder();
    ambInner.addMethod(
        "Lxm/e;",
        "CoreResourceUtil.java",
        "l1",
        new String[] {ThemeAnchors.DESC_INFO_DESC},
        "I",
        ambInner.code(
            ambInner.constString(ThemeAnchors.STR_KEY_INNER_1),
            ambInner.constString(ThemeAnchors.STR_KEY_INNER_2),
            ambInner.retVoid()));
    ambInner.addMethod(
        "Lxm/e;",
        "CoreResourceUtil.java",
        "l2",
        new String[] {ThemeAnchors.DESC_INFO_DESC},
        "I",
        ambInner.code(
            ambInner.constString(ThemeAnchors.STR_KEY_INNER_1),
            ambInner.constString(ThemeAnchors.STR_KEY_INNER_2),
            ambInner.retVoid()));
    ambInner.addMethod(
        "Lxm/e;",
        "CoreResourceUtil.java",
        "k",
        new String[] {ThemeAnchors.DESC_INFO_DESC},
        "I",
        ambInner.code(ambInner.constString(ThemeAnchors.STR_KEY_OUTER), ambInner.retVoid()));
    ThemeAnchors.Result ambKey =
        ThemeAnchors.scan(Collections.singletonList(ambInner.build()), false, true, false);
    check(
        ambKey.keyCheckInner == null
            && ambKey.keyCheckInnerHits == 2
            && ambKey.keyCheckOuter != null
            && ambKey.keyCheckOuterHits == 1,
        "ambiguous inner keyCheck skipped fail-safe while unique outer k() resolves");
  }

  private static void testMalformedDexAndPrefilter() {
    check(ThemeDex.parse(null) == null, "null dex rejected");
    check(ThemeDex.parse(new byte[16]) == null, "short dex rejected");
    check(ThemeDex.parse(new byte[200]) == null, "non-dex magic rejected");

    // Valid DEX with no anchor strings is skipped by the raw byte prefilter (dexParsed == 0).
    DexBuilder empty = new DexBuilder();
    empty.addMethod("La/b;", "B.java", "f", new String[0], "V", empty.code(empty.retVoid()));
    byte[] emptyDex = empty.build();
    byte[] badBytes = ("not a dex " + ThemeAnchors.STR_START_TRIAL).getBytes(StandardCharsets.UTF_8);

    ThemeAnchors.Result r =
        ThemeAnchors.scan(Arrays.asList(emptyDex, badBytes), true, true, true);
    check(r.dexScanned == 2 && r.dexParsed == 0, "irrelevant and malformed DEX skipped safely");
  }

  private static void verifyExternalTarget(File path) throws Exception {
    long t0 = System.nanoTime();
    ThemeAnchors.Result all;
    ThemeAnchors.Result localOnly;
    ThemeAnchors.Result trialOnly;
    ThemeAnchors.Result noUpdateOnly;
    if (path.isFile()) {
      all = ThemeAnchors.scanApk(path, true, true, true, true);
      localOnly = ThemeAnchors.scanApk(path, false, true, false, false);
      trialOnly = ThemeAnchors.scanApk(path, false, false, true, false);
      noUpdateOnly = ThemeAnchors.scanApk(path, false, false, false, true);
    } else {
      File[] files =
          path.listFiles((dir, name) -> name.startsWith("classes") && name.endsWith(".dex"));
      check(files != null && files.length > 0, "no classes*.dex in " + path);
      Arrays.sort(
          files,
          Comparator.comparingInt((File f) -> f.getName().length()).thenComparing(File::getName));
      List<byte[]> blobs = new ArrayList<>();
      for (File f : files) blobs.add(Files.readAllBytes(f.toPath()));
      all = ThemeAnchors.scan(blobs, true, true, true, true);
      localOnly = ThemeAnchors.scan(blobs, false, true, false, false);
      trialOnly = ThemeAnchors.scan(blobs, false, false, true, false);
      noUpdateOnly = ThemeAnchors.scan(blobs, false, false, false, true);
    }
    long ms = (System.nanoTime() - t0) / 1_000_000L;
    System.out.println(
        "External scan (" + ms + " ms, parsed=" + all.dexParsed + "/" + all.dexScanned + "):");
    System.out.println("  startTrial     = " + all.startTrial + " (hits=" + all.startTrialHits + ")");
    System.out.println("  checkTrial     = " + all.checkTrial + " (hits=" + all.checkTrialHits + ")");
    System.out.println(
        "  expireReceiver = " + all.expireReceiver + " (hits=" + all.expireReceiverHits + ")");
    System.out.println(
        "  keyCheckInner  = "
            + all.keyCheckInner
            + " (descIdx="
            + all.keyCheckInnerDescIndex
            + ", hits="
            + all.keyCheckInnerHits
            + ")");
    System.out.println(
        "  keyCheckOuter  = "
            + all.keyCheckOuter
            + " (descIdx="
            + all.keyCheckOuterDescIndex
            + ", hits="
            + all.keyCheckOuterHits
            + ")");
    System.out.println(
        "  keyCheckAlt    = "
            + all.keyCheckAlt
            + " (descIdx="
            + all.keyCheckAltDescIndex
            + ", hits="
            + all.keyCheckAltHits
            + ")");
    System.out.println(
        "  isChinaUser    = " + all.isChinaUser + " (hits=" + all.isChinaUserHits + ")");
    System.out.println("  getCountry     = " + all.getCountry + " (hits=" + all.getCountryHits + ")");
    System.out.println(
        "  isNotChinaUser = " + all.isNotChinaUser + " (hits=" + all.isNotChinaUserHits + ")");
    System.out.println(
        "  upgradeCheck   = " + all.upgradeCheck + " (hits=" + all.upgradeCheckHits + ")");
    System.out.println(
        "  upgradeDownload= " + all.upgradeDownload + " (hits=" + all.upgradeDownloadHits + ")");
    System.out.println(
        "  upgradeInstall = " + all.upgradeInstall + " (hits=" + all.upgradeInstallHits + ")");
    System.out.println(
        "  playUpdateCheck= " + all.playUpdateCheck + " (hits=" + all.playUpdateCheckHits + ")");
    System.out.println(
        "  playUpdateStart= " + all.playUpdateStart + " (hits=" + all.playUpdateStartHits + ")");
    System.out.println(
        "  localOnly parsed="
            + localOnly.dexParsed
            + "/"
            + localOnly.dexScanned
            + ", trialOnly parsed="
            + trialOnly.dexParsed
            + "/"
            + trialOnly.dexScanned
            + ", noUpdateOnly parsed="
            + noUpdateOnly.dexParsed
            + "/"
            + noUpdateOnly.dexScanned);

    check(all.startTrial != null && all.startTrialHits == 1, "real startTrial unique");
    check(all.checkTrial != null && all.checkTrialHits == 1, "real checkTrial unique");
    check(all.expireReceiver != null && all.expireReceiverHits == 1, "real expireReceiver unique");
    check(
        all.keyCheckInner != null
            && all.keyCheckInnerDescIndex == 1
            && all.keyCheckInnerHits == 1,
        "real keyCheckInner unique");
    check(
        all.keyCheckOuter != null
            && all.keyCheckOuterDescIndex == 2
            && all.keyCheckOuterHits == 1,
        "real keyCheckOuter unique");
    check(
        all.keyCheckAlt != null
            && all.keyCheckAltDescIndex == 2
            && all.keyCheckAltHits == 1,
        "real keyCheckAlt unique");
    check(all.isChinaUser != null && all.isChinaUserHits == 1, "real isChinaUser unique");
    check(all.getCountry != null && all.getCountryHits == 1, "real getCountry unique");
    check(all.isNotChinaUser != null && all.isNotChinaUserHits == 1, "real isNotChinaUser unique");
    check(all.upgradeCheck != null && all.upgradeCheckHits == 1, "real upgradeCheck unique");
    check(
        all.upgradeDownload != null && all.upgradeDownloadHits == 1,
        "real upgradeDownload unique");
    check(all.upgradeInstall != null && all.upgradeInstallHits == 1, "real upgradeInstall unique");
    check(
        all.playUpdateCheck != null && all.playUpdateCheckHits == 1,
        "real playUpdateCheck unique");
    check(
        all.playUpdateStart != null && all.playUpdateStartHits == 1,
        "real playUpdateStart unique");
    check(localOnly.dexParsed == 1, "local-only parses only 1 DEX");
    check(trialOnly.dexParsed == 1, "trial-only parses only 1 DEX");
    check(noUpdateOnly.dexParsed == 1, "noupdate-only parses only 1 DEX");
  }

  // ---- Minimal valid DEX builder for self-contained JVM tests ----

  private static final class DexBuilder {
    private static final class ProtoKey implements Comparable<ProtoKey> {
      final String ret;
      final String[] params;

      ProtoKey(String ret, String[] params) {
        this.ret = ret;
        this.params = params;
      }

      @Override
      public int compareTo(ProtoKey o) {
        int c = ret.compareTo(o.ret);
        if (c != 0) return c;
        int n = Math.min(params.length, o.params.length);
        for (int i = 0; i < n; i++) {
          c = params[i].compareTo(o.params[i]);
          if (c != 0) return c;
        }
        return Integer.compare(params.length, o.params.length);
      }

      @Override
      public boolean equals(Object o) {
        return o instanceof ProtoKey && compareTo((ProtoKey) o) == 0;
      }

      @Override
      public int hashCode() {
        return Objects.hash(ret, Arrays.hashCode(params));
      }
    }

    private static final class MethodKey implements Comparable<MethodKey> {
      final String owner;
      final String name;
      final ProtoKey proto;

      MethodKey(String owner, String name, ProtoKey proto) {
        this.owner = owner;
        this.name = name;
        this.proto = proto;
      }

      @Override
      public int compareTo(MethodKey o) {
        int c = owner.compareTo(o.owner);
        if (c != 0) return c;
        c = name.compareTo(o.name);
        if (c != 0) return c;
        return proto.compareTo(o.proto);
      }

      @Override
      public boolean equals(Object o) {
        return o instanceof MethodKey && compareTo((MethodKey) o) == 0;
      }

      @Override
      public int hashCode() {
        return Objects.hash(owner, name, proto);
      }
    }

    private interface Insn {
      void emit(
          List<Short> out, Map<String, Integer> strIdx, Map<MethodKey, Integer> methIdx);
    }

    private static final class MethodDef {
      final MethodKey key;
      final List<Insn> insns;

      MethodDef(MethodKey key, List<Insn> insns) {
        this.key = key;
        this.insns = insns;
      }
    }

    private final TreeSet<String> strings = new TreeSet<>();
    private final TreeSet<String> types = new TreeSet<>();
    private final TreeSet<ProtoKey> protos = new TreeSet<>();
    private final List<MethodKey> registeredMethods = new ArrayList<>();
    private final TreeSet<MethodKey> allMethods = new TreeSet<>();
    private final Map<String, String> classSources = new LinkedHashMap<>();
    private final Map<String, List<MethodDef>> classDefs = new LinkedHashMap<>();

    int method(String owner, String name, String[] params, String ret) {
      addType(owner);
      strings.add(name);
      addType(ret);
      for (String p : params) addType(p);
      ProtoKey pk = new ProtoKey(ret, params.clone());
      protos.add(pk);
      MethodKey mk = new MethodKey(owner, name, pk);
      allMethods.add(mk);
      registeredMethods.add(mk);
      return registeredMethods.size() - 1;
    }

    void addMethod(
        String owner,
        String sourceFile,
        String name,
        String[] params,
        String ret,
        List<Insn> insns) {
      int handle = method(owner, name, params, ret);
      if (sourceFile != null) {
        strings.add(sourceFile);
        classSources.put(owner, sourceFile);
      }
      classDefs.computeIfAbsent(owner, k -> new ArrayList<>()).add(new MethodDef(registeredMethods.get(handle), insns));
    }

    List<Insn> code(Insn... insns) {
      return Arrays.asList(insns);
    }

    Insn constString(String s) {
      strings.add(s);
      return (out, si, mi) -> {
        out.add((short) 0x001a);
        out.add((short) si.get(s).intValue());
      };
    }

    Insn constStringJumbo(String s) {
      strings.add(s);
      return (out, si, mi) -> {
        int id = si.get(s);
        out.add((short) 0x001b);
        out.add((short) (id & 0xffff));
        out.add((short) ((id >>> 16) & 0xffff));
      };
    }

    Insn invoke(int opcode, int methodHandle) {
      MethodKey mk = registeredMethods.get(methodHandle);
      return (out, si, mi) -> {
        out.add((short) (opcode & 0xff));
        out.add((short) mi.get(mk).intValue());
        out.add((short) 0);
      };
    }

    Insn op2(int opcode) {
      return (out, si, mi) -> {
        out.add((short) (opcode & 0xff));
        out.add((short) 0);
      };
    }

    Insn op4(int opcode) {
      return (out, si, mi) -> {
        out.add((short) (opcode & 0xff));
        out.add((short) 0);
        out.add((short) 0);
        out.add((short) 0);
      };
    }

    Insn retVoid() {
      return (out, si, mi) -> out.add((short) 0x000e);
    }

    private void addType(String desc) {
      strings.add(desc);
      types.add(desc);
    }

    byte[] build() {
      List<String> strList = new ArrayList<>(strings);
      Map<String, Integer> strIdx = new HashMap<>();
      for (int i = 0; i < strList.size(); i++) strIdx.put(strList.get(i), i);

      List<String> typeList = new ArrayList<>(types);
      Map<String, Integer> typeIdx = new HashMap<>();
      for (int i = 0; i < typeList.size(); i++) typeIdx.put(typeList.get(i), i);

      List<ProtoKey> protoList = new ArrayList<>(protos);
      Map<ProtoKey, Integer> protoIdx = new HashMap<>();
      for (int i = 0; i < protoList.size(); i++) protoIdx.put(protoList.get(i), i);

      List<MethodKey> methList = new ArrayList<>(allMethods);
      Map<MethodKey, Integer> methIdx = new HashMap<>();
      for (int i = 0; i < methList.size(); i++) methIdx.put(methList.get(i), i);

      List<String> clsList = new ArrayList<>(classDefs.keySet());

      int strOff = 112;
      int typeOff = strOff + strList.size() * 4;
      int protoOff = typeOff + typeList.size() * 4;
      int methOff = protoOff + protoList.size() * 12;
      int clsOff = methOff + methList.size() * 8;
      int dataStart = clsOff + clsList.size() * 32;

      ByteArrayOutputStream data = new ByteArrayOutputStream();
      int[] strDataOff = new int[strList.size()];
      for (int i = 0; i < strList.size(); i++) {
        strDataOff[i] = dataStart + data.size();
        String s = strList.get(i);
        writeUleb(data, s.length());
        byte[] utf8 = s.getBytes(StandardCharsets.UTF_8);
        data.write(utf8, 0, utf8.length);
        data.write(0);
      }

      int[] protoParamOff = new int[protoList.size()];
      for (int i = 0; i < protoList.size(); i++) {
        ProtoKey pk = protoList.get(i);
        if (pk.params.length == 0) continue;
        align4(data, dataStart);
        protoParamOff[i] = dataStart + data.size();
        writeInt(data, pk.params.length);
        for (String p : pk.params) writeShort(data, typeIdx.get(p));
      }

      int[] classDataOff = new int[clsList.size()];
      for (int ci = 0; ci < clsList.size(); ci++) {
        String owner = clsList.get(ci);
        List<MethodDef> defs = new ArrayList<>(classDefs.get(owner));
        defs.sort(Comparator.comparingInt(d -> methIdx.get(d.key)));
        int[] codeOffs = new int[defs.size()];
        for (int j = 0; j < defs.size(); j++) {
          align4(data, dataStart);
          codeOffs[j] = dataStart + data.size();
          List<Short> units = new ArrayList<>();
          for (Insn insn : defs.get(j).insns) insn.emit(units, strIdx, methIdx);
          writeShort(data, 4); // registers_size
          writeShort(data, 1); // ins_size
          writeShort(data, 1); // outs_size
          writeShort(data, 0); // tries_size
          writeInt(data, 0); // debug_info_off
          writeInt(data, units.size());
          for (short u : units) writeShort(data, u & 0xffff);
        }
        classDataOff[ci] = dataStart + data.size();
        writeUleb(data, 0); // static_fields
        writeUleb(data, 0); // instance_fields
        writeUleb(data, 0); // direct_methods
        writeUleb(data, defs.size()); // virtual_methods
        int prevMid = 0;
        for (int j = 0; j < defs.size(); j++) {
          int mid = methIdx.get(defs.get(j).key);
          writeUleb(data, mid - prevMid);
          writeUleb(data, 1); // ACC_PUBLIC
          writeUleb(data, codeOffs[j]);
          prevMid = mid;
        }
      }

      byte[] dataBytes = data.toByteArray();
      byte[] dex = new byte[dataStart + dataBytes.length];
      System.arraycopy(dataBytes, 0, dex, dataStart, dataBytes.length);
      ByteBuffer bb = ByteBuffer.wrap(dex).order(ByteOrder.LITTLE_ENDIAN);
      dex[0] = 'd';
      dex[1] = 'e';
      dex[2] = 'x';
      dex[3] = '\n';
      dex[4] = '0';
      dex[5] = '3';
      dex[6] = '9';
      dex[7] = 0;
      bb.putInt(32, dex.length);
      bb.putInt(36, 112);
      bb.putInt(40, 0x12345678);
      bb.putInt(56, strList.size());
      bb.putInt(60, strOff);
      bb.putInt(64, typeList.size());
      bb.putInt(68, typeOff);
      bb.putInt(72, protoList.size());
      bb.putInt(76, protoOff);
      bb.putInt(88, methList.size());
      bb.putInt(92, methOff);
      bb.putInt(96, clsList.size());
      bb.putInt(100, clsOff);

      for (int i = 0; i < strList.size(); i++) bb.putInt(strOff + i * 4, strDataOff[i]);
      for (int i = 0; i < typeList.size(); i++)
        bb.putInt(typeOff + i * 4, strIdx.get(typeList.get(i)));
      for (int i = 0; i < protoList.size(); i++) {
        int base = protoOff + i * 12;
        bb.putInt(base, 0);
        bb.putInt(base + 4, typeIdx.get(protoList.get(i).ret));
        bb.putInt(base + 8, protoParamOff[i]);
      }
      for (int i = 0; i < methList.size(); i++) {
        MethodKey mk = methList.get(i);
        int base = methOff + i * 8;
        bb.putShort(base, (short) typeIdx.get(mk.owner).intValue());
        bb.putShort(base + 2, (short) protoIdx.get(mk.proto).intValue());
        bb.putInt(base + 4, strIdx.get(mk.name));
      }
      for (int ci = 0; ci < clsList.size(); ci++) {
        String owner = clsList.get(ci);
        int base = clsOff + ci * 32;
        bb.putInt(base, typeIdx.get(owner));
        bb.putInt(base + 4, 1);
        bb.putInt(base + 8, -1);
        bb.putInt(base + 12, 0);
        String src = classSources.get(owner);
        bb.putInt(base + 16, src == null ? -1 : strIdx.get(src));
        bb.putInt(base + 20, 0);
        bb.putInt(base + 24, classDataOff[ci]);
        bb.putInt(base + 28, 0);
      }
      return dex;
    }

    private static void align4(ByteArrayOutputStream out, int base) {
      while (((base + out.size()) & 3) != 0) out.write(0);
    }

    private static void writeShort(ByteArrayOutputStream out, int v) {
      out.write(v & 0xff);
      out.write((v >>> 8) & 0xff);
    }

    private static void writeInt(ByteArrayOutputStream out, int v) {
      out.write(v & 0xff);
      out.write((v >>> 8) & 0xff);
      out.write((v >>> 16) & 0xff);
      out.write((v >>> 24) & 0xff);
    }

    private static void writeUleb(ByteArrayOutputStream out, int v) {
      do {
        int b = v & 0x7f;
        v >>>= 7;
        if (v != 0) b |= 0x80;
        out.write(b);
      } while (v != 0);
    }
  }
}
