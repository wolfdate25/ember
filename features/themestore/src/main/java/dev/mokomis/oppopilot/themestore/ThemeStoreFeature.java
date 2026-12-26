// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.themestore;

import android.content.Context;
import android.view.View;
import android.widget.*;
import dev.mokomis.oppopilot.core.*;
import java.util.*;

/**
 * Hooks for HeyTap Theme Store ({@code com.heytap.themestore}): client-side CN region gate,
 * unsigned local {@code .theme} KeyInfo check, trial-expiry suppression, and update blocking. All
 * switches default to off and in-app targets are resolved structurally from the APK's DEX at Theme
 * Store startup.
 */
public final class ThemeStoreFeature implements Feature {
  private static final String CAVEAT_LIFECYCLE =
      " Requires Zygisk Next and Vector (with Ember enabled for Theme Store). Turning a switch on"
          + " takes effect the next time Theme Store starts (Ember stops Theme Store on save);"
          + " turning it off applies immediately. Targets are resolved structurally from the APK's"
          + " DEX and skipped fail-safe if an update changes an anchor.";

  public static final Fix REGION =
      new Fix(
          "themestore.region",
          "China region gate",
          "Signing in with a non-CN account hits client-side region gates in HeyTap Theme Store.",
          "HeyTap Theme Store checks the signed-in account's country (UserInfoManager and"
              + " AccountService) and disables China-only paths when the account country isn't CN.",
          "Inside com.heytap.themestore only, Ember's hook reports isChinaUser as true, getCountry"
              + " as \"CN\" and isNotChinaUser as false while this switch is on.",
          "Only affects client-side checks inside Theme Store; server-side account or region checks"
              + " are unaffected. Does not touch any other app."
              + CAVEAT_LIFECYCLE);

  public static final Fix LOCAL =
      new Fix(
          "themestore.local",
          "Unsigned local .theme packages",
          "Theme Store rejects custom or locally edited .theme packages that lack a signed KeyInfo.",
          "CoreResourceUtil checks every theme package for a KeyInfo ciphertext and matching"
              + " sub-resource MD5s, returning -52 (missing ciphertext) or -54 (MD5 mismatch) for"
              + " unsigned local packages. Callers treat any non-negative result as a pass.",
          "Runs the original KeyInfo verification and converts only -52 or -54 into 0 when"
              + " DescriptionInfo is non-null. Structural errors (-50, -51, -55, -56) and null"
              + " DescriptionInfo are left untouched.",
          "Only affects KeyInfo validation during theme application; installer paths that inspect"
              + " ciphertext separately are not altered."
              + CAVEAT_LIFECYCLE);

  public static final Fix TRIAL =
      new Fix(
          "themestore.trial",
          "Stop 5-minute trial revert",
          "Trial themes revert back to the default theme automatically after 5 minutes.",
          "TrialAlarmManager schedules expiry alarms (startTrial / checkTrial) and"
              + " ThemeTrialExpireReceiver reverts the active theme, font, live wallpaper,"
              + " SystemUI or lockscreen SKU when the five *_TRIAL_EXPIRE broadcasts fire.",
          "Skips startTrial and checkTrial and ignores only the five *_TRIAL_EXPIRE broadcast"
              + " actions in ThemeTrialExpireReceiver.onReceive. CALL_ACTIVE, RESOURCE_EXPIRE and"
              + " VIP_EXPIRE broadcasts pass through unchanged.",
          "Local .theme imports likely do not use the trial timer; this switch mainly stops store"
              + " theme trials from reverting after 5 minutes. Enable only if you want that"
              + " behaviour."
              + CAVEAT_LIFECYCLE);

  public static final Fix NO_UPDATE =
      new Fix(
          "themestore.noupdate",
          "Block Theme Store updates",
          "Automatic Theme Store updates can change obfuscated internals or break compatibility.",
          "HeyTap Theme Store checks for updates in-app (UpgradeSDK and GooglePlayUpdateManager),"
              + " and system/store installers such as com.oplus.exsystemservice can push silent"
              + " updates through Android's PackageInstaller.",
          "Inside com.heytap.themestore, suppresses UpgradeSDK (checkUpgrade, startDownload,"
              + " install) and GooglePlayUpdateManager update calls. Inside system_server, rejects"
              + " PackageInstaller sessions targeting com.heytap.themestore from non-root/non-shell"
              + " installers while still allowing manual adb/root installs.",
          "Requires Zygisk Next and Vector (with Ember enabled for Theme Store and System"
              + " Framework). In-app update suppression takes effect on the next Theme Store"
              + " launch; external PackageInstaller blocking in system_server requires one soft"
              + " reboot after installing or updating Ember, then toggles live. Turning this off"
              + " restores updates immediately.");

  public String id() {
    return "themestore";
  }

  public String title() {
    return "Theme Store";
  }

  public String description() {
    return "Region gate, unsigned local .theme support, trial-revert and update-blocking hooks for"
        + " HeyTap Theme Store.";
  }

  public int icon() {
    return R.drawable.op_ic_feature_themestore;
  }

  @Override
  public boolean supports(Firmware.Variant variant) {
    return variant == Firmware.Variant.CN;
  }

  public List<Fix> fixes() {
    return Arrays.asList(REGION, LOCAL, TRIAL, NO_UPDATE);
  }

  public List<Requirement> requirements() {
    return Collections.singletonList(
        new Requirement(
            "themestore.hook",
            false,
            "Theme Store hook in Vector",
            "Theme Store switches run inside com.heytap.themestore through Ember's Vector module.",
            "Tap Set up Vector to enable Ember and add Theme Store (com.heytap.themestore) to"
                + " Ember's scope.\n"
                + "Theme Store is stopped automatically so hooks load on its next launch.",
            null,
            null,
            null,
            "Set up Vector",
            (c, root) -> new ThemeStoreRepository(root).setUpVector(),
            (c, root) -> new ThemeStoreRepository(root).hookStatus()));
  }

  public List<DashboardControl> dashboard(Context c, FeatureHost h) throws Exception {
    ThemeStoreRepository repo = new ThemeStoreRepository(h.root());
    ThemeStoreRepository.Status s = repo.read();
    List<DashboardControl> out = new ArrayList<>();
    Object[][] rows = {
      {REGION, ThemeStoreSettings.REGION, "Theme Store region", "Pass CN client-side checks"},
      {LOCAL, ThemeStoreSettings.LOCAL, "Local .theme support", "Allow unsigned local .theme"},
      {TRIAL, ThemeStoreSettings.TRIAL, "Stop trial revert", "Keep trial themes past 5 min"},
      {NO_UPDATE, ThemeStoreSettings.NO_UPDATE, "Block Theme Store updates", "Keep current APK"},
    };
    for (Object[] r : rows) {
      String key = (String) r[1];
      String label = (String) r[2];
      boolean needsSystemReboot =
          ThemeStoreSettings.NO_UPDATE.equals(key) && !s.systemHookReadyLogged();
      out.add(
          new DashboardControl(
                  label,
                  (String) r[3],
                  needsSystemReboot && s.on(key)
                      ? "In-app active on launch; soft reboot to load system install guard"
                      : "Saved setting; loads when Theme Store starts",
                  s.on(key),
                  "themestore",
                  needsSystemReboot
                      ? "Saves the switch and stops Theme Store so in-app checks stop on next"
                          + " launch. Soft reboot once to activate system_server install blocking."
                      : "Saves the switch and stops Theme Store so the hook loads on next launch.",
                  "Turns the switch off immediately (no restart needed).",
                  on -> {
                    String res = repo.set(key, on ? 1 : 0);
                    if (on && needsSystemReboot) h.softRebootPending(label);
                    return res;
                  })
              .fixes((Fix) r[0]));
    }
    return out;
  }

  public View createPage(Context c, FeatureHost h) {
    LinearLayout page = Views.page(c);
    ThemeStoreRepository repo = new ThemeStoreRepository(h.root());
    LinearLayout body = new LinearLayout(c);
    body.setOrientation(LinearLayout.VERTICAL);
    Runnable[] refresh = new Runnable[1];
    refresh[0] =
        () ->
            h.load(
                "Reading Theme Store settings",
                repo::read,
                s -> render(body, s, repo, h, refresh[0]));
    Views.header(
        page,
        title(),
        description(),
        () -> {
          VectorCli.invalidate(h.root());
          refresh[0].run();
        });
    page.addView(body);
    refresh[0].run();
    return Views.scroll(page);
  }

  private void render(
      LinearLayout body,
      ThemeStoreRepository.Status s,
      ThemeStoreRepository repo,
      FeatureHost h,
      Runnable refresh) {
    body.removeAllViews();

    toggle(
        Views.fixCard(body, REGION),
        s,
        repo,
        h,
        refresh,
        ThemeStoreSettings.REGION,
        "China region gate",
        null);
    toggle(
        Views.fixCard(body, LOCAL),
        s,
        repo,
        h,
        refresh,
        ThemeStoreSettings.LOCAL,
        "Unsigned local .theme packages",
        null);
    toggle(
        Views.fixCard(body, TRIAL),
        s,
        repo,
        h,
        refresh,
        ThemeStoreSettings.TRIAL,
        "Stop 5-minute trial revert",
        "Note: local .theme imports likely do not use the trial timer; this switch mainly stops"
            + " store theme trials from reverting after 5 minutes.");
    toggle(
        Views.fixCard(body, NO_UPDATE),
        s,
        repo,
        h,
        refresh,
        ThemeStoreSettings.NO_UPDATE,
        "Block Theme Store updates",
        "In-app checks stop on next Theme Store launch. Blocking silent system/store installs in"
            + " system_server requires one soft reboot after updating Ember; manual adb/root"
            + " installs stay allowed.");

    setupCard(body, s, repo, h, refresh);

    LinearLayout undo = Views.card(body);
    Views.title(undo, "Turn everything off");
    Views.body(
        undo,
        "Clears every Theme Store switch so all hooks pass straight through to stock Theme Store"
            + " behaviour immediately.");
    Views.dangerButton(
        Views.actions(undo),
        "Turn everything off…",
        () ->
            h.confirm(
                "Turn off all Theme Store hooks?",
                "Region gate, local .theme support, trial-revert and update-blocking hooks return"
                    + " to stock Theme Store behaviour immediately.",
                "Turn off",
                () ->
                    h.task(
                        "Turning off Theme Store hooks",
                        repo::resetAll,
                        msg -> {
                          h.message(msg);
                          refresh.run();
                        })));

    LinearLayout details = Views.card(body);
    LinearLayout more =
        Views.disclosure(details, "Technical details", "themestore.details", false);
    StringBuilder raw = new StringBuilder();
    for (Map.Entry<String, Integer> e : s.values.entrySet()) {
      raw.append(e.getKey())
          .append(" = ")
          .append(e.getValue())
          .append(s.raw.containsKey(e.getKey()) ? "" : " (default)")
          .append('\n');
    }
    raw.append("Theme Store app: ")
        .append(s.themeStoreApp)
        .append("\nEmber in Vector: ")
        .append(s.emberModule == null ? "unknown" : s.emberModule)
        .append("\nIn Vector scope: ")
        .append(s.inVectorScope == null ? "unknown" : s.inVectorScope);
    if (!s.hookLines.isEmpty()) {
      raw.append("\nVector log:");
      for (String line : s.hookLines) raw.append("\n  ").append(line);
    } else {
      raw.append("\nVector log: none");
    }
    Views.output(more, raw.toString());
  }

  private static void setupCard(
      LinearLayout body,
      ThemeStoreRepository.Status s,
      ThemeStoreRepository repo,
      FeatureHost h,
      Runnable refresh) {
    LinearLayout card = Views.card(body);
    Views.title(card, "On this tablet");

    boolean appOn = s.appEnabled();
    Views.statusRow(
        card,
        "HeyTap Theme Store",
        appOn,
        appOn ? "Enabled" : "disabled".equals(s.themeStoreApp) ? "Disabled" : "Not installed");

    CheckResult hooks = ThemeStoreRepository.hookStatus(s);
    Views.statusRow(
        card,
        "Theme Store hooks",
        hooks.state == CheckResult.State.MET
            ? Boolean.TRUE
            : hooks.state == CheckResult.State.MISSING ? Boolean.FALSE : null,
        hooks.state == CheckResult.State.MET
            ? "Ready"
            : hooks.state == CheckResult.State.MISSING ? "Not ready" : "Unknown");
    Views.caption(card, hooks.detail);

    if (s.on(ThemeStoreSettings.NO_UPDATE) || s.systemHookReadyLogged()) {
      boolean sysReady = s.systemHookReadyLogged();
      Views.statusRow(
          card,
          "System install guard",
          sysReady ? Boolean.TRUE : Boolean.FALSE,
          sysReady ? "Loaded in system_server" : "Needs soft reboot");
    }

    if (appOn && (s.vectorNeedsSetup() || hooks.state != CheckResult.State.MET)) {
      Views.button(
          Views.actions(card),
          "Set up Vector…",
          () ->
              h.confirm(
                  "Set up Vector for Theme Store?",
                  "Enables Ember in Vector, adds com.heytap.themestore to Ember's scope without"
                      + " removing other ticked apps, and stops Theme Store so hooks load on its"
                      + " next launch.",
                  "Set up",
                  () ->
                      h.task(
                          "Setting up Vector for Theme Store",
                          repo::setUpVector,
                          msg -> {
                            h.message(msg);
                            refresh.run();
                          })));
    }
  }

  private static void toggle(
      LinearLayout card,
      ThemeStoreRepository.Status s,
      ThemeStoreRepository repo,
      FeatureHost h,
      Runnable refresh,
      String key,
      String label,
      String extraNote) {
    boolean on = s.on(key);
    Views.statusRow(card, label, on, on ? "ON" : "OFF");
    Views.caption(
        card,
        "Saved setting. Turning on stops Theme Store so the hook loads next launch; turning off"
            + " applies live.");
    Runnable apply =
        () ->
            h.confirm(
                on ? "Turn off " + label + "?" : "Turn on " + label + "?",
                (on
                        ? "Stock Theme Store behaviour returns immediately."
                        : "Saves the switch and stops Theme Store so the hook installs the next"
                            + " time you open it.")
                    + (extraNote == null || on ? "" : "\n\n" + extraNote),
                on ? "Turn off" : "Turn on",
                () ->
                    h.task(
                        on ? "Turning off " + label : "Turning on " + label,
                        () -> repo.set(key, on ? 0 : 1),
                        msg -> {
                          h.message(msg);
                          if (!on
                              && ThemeStoreSettings.NO_UPDATE.equals(key)
                              && !s.systemHookReadyLogged()) {
                            h.softRebootPending(label);
                          }
                          refresh.run();
                        }));
    if (on) Views.button(Views.actions(card), "Turn off…", apply);
    else Views.primaryButton(Views.actions(card), "Turn on…", apply);
  }
}
