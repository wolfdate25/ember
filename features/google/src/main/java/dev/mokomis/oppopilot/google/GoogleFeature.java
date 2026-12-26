// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.google;

import android.content.Context;
import android.content.Intent;
import android.view.View;
import android.widget.*;
import dev.mokomis.oppopilot.core.*;
import dev.mokomis.oppopilot.google.search.QuickSearchActivity;
import java.util.*;

/**
 * Google integrations for China ColorOS, merged from ColorCTS: Circle to Search on the gesture
 * bar, "Hey Google", the power button for the assistant, and protecting Google's apps from the
 * HeyTap store. Hooks run in Ember's Vector module; settings are root-written properties.
 */
public final class GoogleFeature implements Feature {
  static final String CAVEAT_RESTART =
      " Requires Zygisk Next and Vector (with Ember enabled in Vector). Turning a switch on takes"
          + " effect after a soft reboot; turning it off applies straight away.";

  public static final Fix CTS =
      new Fix(
          "google.cts",
          "Circle to Search on the gesture bar",
          "China ColorOS sends a long-press on the gesture bar to Breeno, so Circle to Search"
              + " never opens.",
          "Android's Circle to Search runs through a system service that China firmware never"
              + " starts, and ColorOS's own launcher and SystemUI send the gesture-bar long-press"
              + " to Breeno screen recognition instead. The Google app also only offers Circle to"
              + " Search on devices it recognises.",
          "Ember's hook starts the contextual search service and points it at the Google app, lets"
              + " only SystemUI and the launcher use it, and sends the long-press there. Inside the"
              + " Google app only, the device reports itself as a Pixel. You can set how long to"
              + " hold and a short delay before the search opens.",
          "Needs the Google app installed and enabled, and works best with Google as the default"
              + " digital assistant. Breeno is disabled while this or another Google assistant"
              + " feature is on. ColorOS updates can rename the classes the hooks look for."
              + CAVEAT_RESTART);

  public static final Fix CORNER_ASSIST =
      new Fix(
          "google.cornerassist",
          "Corner swipe opens the assistant",
          "Swiping inward from the bottom-left or bottom-right corner does not launch Google"
              + " Assistant or Gemini on China ColorOS.",
          "ColorOS's launcher disables the corner-swipe assistant signal on China builds, and"
              + " SystemUI drops corner-swipe assist requests behind an export-region check.",
          "Ember restores the launcher's corner-assistant availability callback and lets"
              + " corner-swipe assist requests pass SystemUI's region gate to open your default"
              + " digital assistant (Google / Gemini) without hijacking them into Circle to Search.",
          "Needs gesture navigation and Google set as the default digital assistant. Breeno is"
              + " disabled while this or another Google assistant feature is on."
              + CAVEAT_RESTART);

  public static final Fix HOTWORD =
      new Fix(
          "google.hotword",
          "\"Hey Google\"",
          "The Google app can't use the wake-word hardware on China ColorOS, and loses its voice"
              + " service at every restart.",
          "\"Hey Google\" needs permissions Android only gives to system apps, and on China"
              + " firmware the Google app is an ordinary app. Android also drops it as the voice"
              + " service at every startup for the same reason.",
          "Reports those permissions as granted to the Google app only, keeps Google as the voice"
              + " service when it's the selected assistant, and restores it after startup. ColorOS's"
              + " background freezer (Hans) is also stopped from freezing the Google app, whose"
              + " voice process has to stay awake to hear the wake word. Turning"
              + " it on or off also stops the Google app so it starts fresh.",
          "Google must be the default digital assistant, and you need to set up Voice Match"
              + " once in the Google app: Settings → Google Assistant → \"Hey Google\" & Voice"
              + " Match. Not checked here with the screen off or"
              + " under battery saver."
              + CAVEAT_RESTART);

  public static final Fix POWER_KEY =
      new Fix(
          "google.powerkey",
          "Power button opens the assistant",
          "Holding the power button opens Breeno even when Google is your assistant.",
          "ColorOS only opens the system assistant from the power button when the Breeno feature"
              + " is off and the Google app is a system app. China builds fail both checks, and"
              + " SystemUI drops the power-button assist request.",
          "For that one call, ColorOS's checks are told Breeno is off and Google is present, and"
              + " power-button assist requests open the voice session directly. The Google app is"
              + " kept from being frozen in the background so the session can open.",
          "Google must be the default digital assistant." + CAVEAT_RESTART);

  public static final Fix GUARD =
      new Fix(
          "google.guard",
          "Protect Google apps",
          "The HeyTap app store can disable or hide Play Store, Play Services, the Google app and"
              + " Gemini.",
          "OPPO's app store has been seen disabling Google's core apps on China firmware, which"
              + " breaks sign-in, updates and everything above. If Gemini is disabled, the power"
              + " button and Hey Google stop working (the assistant session routes through Gemini),"
              + " and re-enabling it alone doesn't fix it until a soft reboot.",
          "Requests from the HeyTap store to disable or hide Play Store, Play Services, Google"
              + " Services Framework, the Google app or Gemini are refused, and ColorOS's"
              + " pms_restore safe mode is stopped from rolling Play Store back to its system"
              + " stub. You and every other app can still disable them.",
          "Only covers the two OPPO store package names." + CAVEAT_RESTART);

  public static final Fix GLOBAL_SEARCH =
      new Fix(
          "google.globalsearch",
          "Replace Global Search",
          "Swiping down on the home screen or tapping the dock search opens China-only HeyTap"
              + " Global Search.",
          "ColorOS China routes home swipe-down and dock search intents to"
              + " com.heytap.quicksearchbox, which shows Chinese web recommendations and ads.",
          "Inside System Launcher and SystemUI (through Vector), Ember intercepts Global Search"
              + " and gs:// search launches and opens Ember's built-in Quick Search (Korean"
              + " Choseong app search, calculator, settings shortcuts and Google/Naver/YouTube"
              + " web search) or another installed search app instead. Switching targets restarts"
              + " the launcher immediately—no soft reboot needed once hooks are loaded.",
          "Requires Zygisk Next and Vector with Ember enabled for System Launcher and System UI."
              + " You can keep com.heytap.quicksearchbox suspended.");

  public String id() {
    return "google";
  }

  public String title() {
    return "Google Integrations";
  }

  public String description() {
    return "Circle to Search, Global Search redirect, corner swipe, \"Hey Google\" and the"
        + " assistant on China ColorOS.";
  }

  public int icon() {
    return R.drawable.op_ic_feature_google;
  }

  @Override
  public boolean supports(Firmware.Variant variant) {
    return variant == Firmware.Variant.CN;
  }

  public List<Fix> fixes() {
    return Arrays.asList(CTS, GLOBAL_SEARCH, CORNER_ASSIST, HOTWORD, POWER_KEY, GUARD);
  }

  public List<Requirement> requirements() {
    return Arrays.asList(
        new Requirement(
            "google.app",
            false,
            "Google app enabled",
            "Circle to Search and \"Hey Google\" are part of the Google app, which China ColorOS"
                + " ships disabled or leaves out.",
            "Install the Google app from a trusted store if it's missing.\n"
                + "If it's disabled, tap Enable Google app.",
            null,
            null,
            null,
            "Enable Google app",
            (c, root) -> new GoogleRepository(root).enableGoogleApp(),
            (c, root) -> {
              GoogleRepository.Status s = new GoogleRepository(root).read();
              switch (s.googleApp) {
                case "enabled":
                  return CheckResult.met("The Google app is installed and enabled.");
                case "disabled":
                  return CheckResult.missing("The Google app is installed but disabled.");
                default:
                  return CheckResult.missing("The Google app isn't installed.");
              }
            }),
        new Requirement(
            "google.assistant",
            false,
            "Google as default assistant",
            "The power button, \"Hey Google\" and Circle to Search's fallback go to the default"
                + " digital assistant.",
            "Tap Make Google the assistant.\n"
                + "If Android refuses, open Settings → Apps → Default apps → Digital assistant app and"
                + " choose Google.",
            null,
            null,
            null,
            "Make Google the assistant",
            (c, root) -> new GoogleRepository(root).makeGoogleAssistant(),
            (c, root) ->
                new GoogleRepository(root).read().googleAssistantDefault()
                    ? CheckResult.met("Google is the default digital assistant.")
                    : CheckResult.missing("Google isn't the default digital assistant.")),
        new Requirement(
            "google.hook",
            false,
            "Ember's Google hooks in Vector",
            "The Google integrations run as part of Ember's Vector module, in the system framework,"
                + " SystemUI, the launcher and the Google app.",
            "Tap Set up Vector: it turns off ColorCTS and MiCTS, turns Ember on and adds System"
                + " UI, System Launcher and Google to Ember's scope.\n"
                + SoftReboot.MANUAL,
            null,
            null,
            null,
            "Set up Vector",
            (c, root) -> new GoogleRepository(root).setUpVector(),
            (c, root) -> new GoogleRepository(root).hookStatus()));
  }

  public List<DashboardControl> dashboard(Context c, FeatureHost h) throws Exception {
    GoogleRepository repo = new GoogleRepository(h.root());
    Map<String, Integer> values = repo.readSwitchValues();
    String gsTarget =
        GlobalSearchSettings.normalize(
            h.root()
                .run(Shell.guard() + "getprop " + GlobalSearchSettings.PROP + " 2>/dev/null || true\n")
                .trim());
    boolean gsOn = !gsTarget.isEmpty();
    List<DashboardControl> out = new ArrayList<>();
    out.add(
        new DashboardControl(
                "Global Search",
                gsOn
                    ? "Redirects to " + GlobalSearchSettings.labelFor(gsTarget)
                    : "Stock HeyTap Global Search",
                gsOn ? "Active on home swipe-down & dock" : "Off",
                gsOn,
                "google",
                "",
                "",
                null)
            .fixes(GLOBAL_SEARCH));
    Object[][] rows = {
      {CTS, GoogleSettings.CTS, "Circle to Search", "Long-press the gesture bar"},
      {CORNER_ASSIST, GoogleSettings.CORNER_ASSIST, "Corner swipe assistant", "Swipe from bottom corners for Google"},
      {HOTWORD, GoogleSettings.HOTWORD, "\"Hey Google\"", "Wake word and voice service"},
      {POWER_KEY, GoogleSettings.POWER_KEY, "Power button assistant", "Hold power for Google"},
      {GUARD, GoogleSettings.GUARD, "Protect Google apps", "HeyTap store can't disable them"},
    };
    for (Object[] r : rows) {
      String key = (String) r[1];
      out.add(
          new DashboardControl(
                  (String) r[2],
                  (String) r[3],
                  "Saved setting; takes effect on a soft reboot",
                  values.getOrDefault(key, 0) == 1,
                  "google",
                  "Saved. It loads at your next soft reboot.",
                  "Turned off.",
                  on -> {
                    String r2 = repo.set(key, on ? 1 : 0);
                    if (on) h.softRebootPending((String) r[2]);
                    return r2;
                  })
              .fixes((Fix) r[0]));
    }
    return out;
  }

  private static final class GoogleSnapshot {
    final GoogleRepository.Status google;
    final GlobalSearchRepository.Status search;

    GoogleSnapshot(GoogleRepository.Status google, GlobalSearchRepository.Status search) {
      this.google = google;
      this.search = search;
    }
  }

  public View createPage(Context c, FeatureHost h) {
    LinearLayout page = Views.page(c);
    GoogleRepository repo = new GoogleRepository(h.root());
    GlobalSearchRepository searchRepo = new GlobalSearchRepository(h.root());
    LinearLayout body = new LinearLayout(c);
    body.setOrientation(LinearLayout.VERTICAL);
    Runnable[] refresh = new Runnable[1];
    refresh[0] =
        () ->
            h.load(
                "Reading Google integrations",
                () -> new GoogleSnapshot(repo.read(), searchRepo.read()),
                snap -> render(body, snap.google, snap.search, repo, searchRepo, h, refresh[0]));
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
      GoogleRepository.Status s,
      GlobalSearchRepository.Status gs,
      GoogleRepository repo,
      GlobalSearchRepository searchRepo,
      FeatureHost h,
      Runnable refresh) {
    body.removeAllViews();
    migration(body, s, repo, h, refresh);

    renderGlobalSearch(Views.fixCard(body, GLOBAL_SEARCH), gs, searchRepo, h, refresh);

    LinearLayout cts = Views.fixCard(body, CTS);
    toggle(cts, s, repo, h, refresh, GoogleSettings.CTS, "Circle to Search on the gesture bar",
        "The Google app is stopped so it starts fresh.");
    if (s.on(GoogleSettings.CTS)) {
      Views.divider(cts);
      Views.heading(cts, "Hold time");
      choices(cts, s, repo, h, refresh, GoogleSettings.HOLD, new int[] {0, 300, 400, 500, 600}, "ColorOS (800 ms)");
      Views.heading(cts, "Delay before the search opens");
      Views.caption(cts, "Raise it if the screenshot catches the gesture animation.");
      choices(cts, s, repo, h, refresh, GoogleSettings.DELAY, new int[] {0, 150, 250, 400}, null);
    }

    toggle(Views.fixCard(body, CORNER_ASSIST), s, repo, h, refresh, GoogleSettings.CORNER_ASSIST,
        "Corner swipe opens the assistant", null);
    toggle(Views.fixCard(body, HOTWORD), s, repo, h, refresh, GoogleSettings.HOTWORD, "\"Hey Google\"",
        "The voice service is updated and the Google app is stopped so it starts fresh. Then set"
            + " up Voice Match in the Google app (Settings → Google Assistant → \"Hey Google\" &"
            + " Voice Match) if you haven't.");
    toggle(Views.fixCard(body, POWER_KEY), s, repo, h, refresh, GoogleSettings.POWER_KEY,
        "Power button opens the assistant", null);
    toggle(Views.fixCard(body, GUARD), s, repo, h, refresh, GoogleSettings.GUARD, "Protect Google apps", null);

    setupCard(body, s, repo, h, refresh);

    LinearLayout undo = Views.card(body);
    Views.title(undo, "Turn everything off");
    Views.body(
        undo,
        "Clears every Google setting so all the hooks pass straight through to ColorOS. Google's"
            + " voice service is cleared if it was set, and the Google app is stopped.");
    Views.dangerButton(
        Views.actions(undo),
        "Turn everything off…",
        () ->
            h.confirm(
                "Turn off all Google integrations?",
                "Gesture bar, corner swipe, \"Hey Google\", power button and app protection go"
                    + " back to ColorOS's behaviour straight away. Nothing restarts.",
                "Turn off",
                () -> h.task("Turning off Google integrations", repo::resetAll, r -> refresh.run())));

    LinearLayout details = Views.card(body);
    LinearLayout more = Views.disclosure(details, "Technical details", "google.details", false);
    StringBuilder raw = new StringBuilder();
    for (Map.Entry<String, Integer> e : s.values.entrySet())
      raw.append(e.getKey()).append(" = ").append(e.getValue())
          .append(s.raw.containsKey(e.getKey()) ? "" : " (default)").append('\n');
    raw.append("Google app: ").append(s.googleApp)
        .append("\nAssistant: ").append(s.assistant.isEmpty() ? "none" : s.assistant)
        .append("\nVoice service: ").append(s.voiceService.isEmpty() ? "none" : s.voiceService)
        .append("\nHooks ready in: ").append(s.ready.isEmpty() ? "none" : String.join(", ", s.ready));
    Views.output(more, raw.toString());
  }

  /**
   * Everything the integrations need on the tablet, each with a read-back status and a confirmed
   * action that does it in Ember: Vector, the Google app, the default assistant and screen context.
   */
  private static void setupCard(
      LinearLayout body, GoogleRepository.Status s, GoogleRepository repo, FeatureHost h, Runnable refresh) {
    LinearLayout card = Views.card(body);
    Views.title(card, "On this tablet");

    CheckResult hooks = GoogleRepository.hookStatus(s);
    Views.statusRow(
        card,
        "Ember's Google hooks",
        hooks.state == CheckResult.State.MET ? Boolean.TRUE : hooks.state == CheckResult.State.MISSING ? Boolean.FALSE : null,
        hooks.state == CheckResult.State.MET ? "Loaded" : hooks.state == CheckResult.State.MISSING ? "Not ready" : "Unknown");
    Views.caption(card, hooks.detail);
    if (s.vectorNeedsSetup() || hooks.state != CheckResult.State.MET)
      action(
          card, h, refresh,
          "Set up Vector…",
          "Set up Vector for Ember?",
          (s.conflict() ? "Turns off ColorCTS/MiCTS in Vector (they hook the same code). " : "")
              + "Turns Ember on and saves its scope as System Framework, System UI, System Launcher"
              + " and Google, keeping anything else already ticked. Saving the scope again also"
              + " fixes Vector forgetting it after a re-root. Loads at the next soft reboot.",
          "Set up",
          repo::setUpVector,
          "Vector setup");

    Views.divider(card);
    boolean appOn = s.googleApp.equals("enabled");
    Views.statusRow(card, "Google app", appOn, appOn ? "Enabled" : s.googleApp.equals("disabled") ? "Disabled" : "Not installed");
    if (s.googleApp.equals("disabled"))
      action(card, h, refresh, "Enable Google app…", "Enable the Google app?",
          "China ColorOS ships it disabled. It's enabled with Android's package manager.", "Enable",
          repo::enableGoogleApp, null);

    if (!s.geminiApp.equals("absent")) {
      boolean geminiOn = s.geminiApp.equals("enabled");
      Views.statusRow(card, "Gemini", geminiOn, geminiOn ? "Enabled" : "Disabled");
      if (!geminiOn) {
        Views.caption(
            card,
            "The power button and Hey Google route the assistant session through Gemini. While it's"
                + " disabled, both stop working. \"Protect Google apps\" keeps the HeyTap store from"
                + " disabling it.");
        action(card, h, refresh, "Enable Gemini…", "Enable Gemini?",
            "The assistant session routes through Gemini, so disabling it breaks the power button"
                + " and Hey Google. Re-enabling needs a soft reboot to restore the live session.",
            "Enable", repo::enableGemini, "Gemini re-enabled");
      }
    }

    boolean assistant = s.googleAssistantDefault();
    Views.statusRow(card, "Default digital assistant", assistant, assistant ? "Google" : s.assistant.isEmpty() ? "None" : "Not Google");
    if (!assistant && appOn)
      action(card, h, refresh, "Make Google the assistant…", "Make Google the default assistant?",
          "Uses Android's own assistant role, then checks that the role and the assistant setting"
              + " both show Google. If Android refuses, choose it in Settings → Apps → Default apps.",
          "Make default", repo::makeGoogleAssistant, null);

    boolean screen = s.screenContext();
    Views.statusRow(card, "Assistant can see the screen", screen, screen ? "ON" : "OFF");
    Views.caption(card, "Android's \"Use text from screen\" and \"Use screenshot\", so the assistant"
        + " and Circle to Search can use what's on screen.");
    if (!screen)
      action(card, h, refresh, "Turn on…", "Let the assistant see the screen?",
          "Turns on \"Use text from screen\" and \"Use screenshot\" for the default assistant.",
          "Turn on", repo::allowScreenContext, null);

    PackageSwitch.State b = s.breeno;
    if (b != null) {
      boolean off = b.allDisabled();
      boolean any = !b.states.values().stream().allMatch("absent"::equals);
      Views.statusRow(
          card,
          "Breeno (ColorOS assistant)",
          !any ? null : off,
          !any ? "Not installed" : off ? (b.ours.isEmpty() ? "Disabled" : "Disabled by Ember") : "Enabled");
      Views.caption(
          card,
          "Disabled automatically while Circle to Search, \"Hey Google\" or the power-button"
              + " assistant is on, so it can't compete for the gesture bar, power button or wake word."
              + " Ember only re-enables packages it disabled itself.");
    }

    Views.callout(
        card,
        Views.Tone.WARNING,
        "Soft reboot only",
        "When you've finished changing settings, do one soft reboot from the side bar. On a"
            + " temporary root a full reboot loses root.");
  }

  private static void action(
      LinearLayout card, FeatureHost h, Runnable refresh, String button, String title,
      String message, String verb, java.util.concurrent.Callable<String> work, String pending) {
    Views.button(
        Views.actions(card),
        button,
        () ->
            h.confirm(title, message, verb, () ->
                h.task(title.replace("?", ""), work, r -> {
                  h.message(r);
                  if (pending != null) h.softRebootPending(pending);
                  refresh.run();
                })));
  }

  /** ColorCTS migration: warn while it's enabled, and offer to copy its settings. */
  private static void migration(
      LinearLayout body, GoogleRepository.Status s, GoogleRepository repo, FeatureHost h, Runnable refresh) {
    boolean enabled = "enabled".equals(s.colorCtsModule);
    if (!s.colorCtsInstalled && !enabled) return;
    LinearLayout card = Views.card(body);
    Views.title(card, "Moving from ColorCTS");
    if (enabled)
      Views.callout(
          card,
          Views.Tone.WARNING,
          "ColorCTS is still enabled in Vector",
          "Ember won't turn anything on while it is, because both would hook the same code. Use"
              + " Set up Vector below, then soft reboot. Its settings stay readable for the import."
              + " Ember doesn't uninstall other apps.");
    else
      Views.body(card, "ColorCTS is off in Vector. You can uninstall it once Ember's hooks work.");
    if (s.colorCtsPrefs || s.colorCtsInstalled)
      Views.button(
          Views.actions(card),
          "Import ColorCTS settings…",
          () ->
              h.task(
                  "Reading ColorCTS settings",
                  repo::colorCtsSettings,
                  values ->
                      h.confirm(
                          "Use ColorCTS's settings?",
                          describe(values)
                              + (s.untouched() ? "" : "\n\nThis replaces the Google settings already saved in Ember."),
                          "Import",
                          () -> h.task("Importing ColorCTS settings", () -> repo.setAll(values), r -> {
                            h.softRebootPending("ColorCTS settings");
                            refresh.run();
                          }))));
  }

  private static String describe(Map<String, Integer> v) {
    return "Circle to Search: " + onOff(v.get(GoogleSettings.CTS))
        + "\nHold time: " + (v.get(GoogleSettings.HOLD) == 0 ? "ColorOS default" : v.get(GoogleSettings.HOLD) + " ms")
        + "\nDelay: " + v.get(GoogleSettings.DELAY) + " ms"
        + "\nCorner swipe assistant: " + onOff(v.get(GoogleSettings.CORNER_ASSIST))
        + "\n\"Hey Google\": " + onOff(v.get(GoogleSettings.HOTWORD))
        + "\nPower button assistant: " + onOff(v.get(GoogleSettings.POWER_KEY))
        + "\nProtect Google apps: " + onOff(v.get(GoogleSettings.GUARD));
  }

  private static String onOff(Integer v) {
    return v != null && v == 1 ? "on" : "off";
  }

  private static void toggle(
      LinearLayout card,
      GoogleRepository.Status s,
      GoogleRepository repo,
      FeatureHost h,
      Runnable refresh,
      String key,
      String label,
      String sideEffect) {
    boolean on = s.on(key);
    Views.statusRow(card, label, on, on ? "ON" : "OFF");
    Views.caption(card, "Saved setting. Turning on loads at the next soft reboot; you can change"
        + " several settings first.");
    Runnable apply =
        () ->
            h.confirm(
                on ? "Turn off " + label + "?" : "Turn on " + label + "?",
                (on ? "ColorOS's own behaviour returns straight away." : "Takes effect after a soft reboot.")
                    + (sideEffect == null ? "" : " " + sideEffect)
                    + (Arrays.asList(GoogleRepository.REPLACES_BREENO).contains(key)
                        ? on
                            ? " If no other Google assistant feature is on, Breeno is re-enabled"
                                + " (only what Ember disabled)."
                            : " Breeno (ColorOS's assistant and its screen recognition)"
                                + " is disabled while any Google assistant feature is on."
                        : ""),
                on ? "Turn off" : "Turn on",
                () ->
                    h.task(
                        on ? "Turning off " + label : "Turning on " + label,
                        () -> repo.set(key, on ? 0 : 1),
                        r -> {
                          if (!on) h.softRebootPending(label);
                          refresh.run();
                        }));
    if (on) Views.button(Views.actions(card), "Turn off…", apply);
    else Views.primaryButton(Views.actions(card), "Turn on…", apply);
  }

  private static void choices(
      LinearLayout card,
      GoogleRepository.Status s,
      GoogleRepository repo,
      FeatureHost h,
      Runnable refresh,
      String key,
      int[] options,
      String zeroLabel) {
    int current = s.values.get(key);
    LinearLayout row = Views.actions(card);
    for (int v : options) {
      String label = v == 0 && zeroLabel != null ? zeroLabel : v + " ms";
      Runnable pick = () -> h.task("Saving", () -> repo.set(key, v), r -> refresh.run());
      if (v == current) Views.primaryButton(row, "✓ " + label, pick);
      else Views.button(row, label, pick);
    }
    boolean listed = false;
    for (int v : options) listed |= v == current;
    if (!listed) Views.caption(card, "Currently " + current + " ms (imported).");
  }

  private static void renderGlobalSearch(
      LinearLayout card,
      GlobalSearchRepository.Status gs,
      GlobalSearchRepository repo,
      FeatureHost h,
      Runnable refresh) {
    Views.statusRow(
        card,
        "Redirect target",
        gs.enabled() ? Boolean.TRUE : null,
        GlobalSearchSettings.labelFor(gs.targetPkg));
    Views.statusRow(
        card,
        "Launcher hook",
        gs.hookLogged ? Boolean.TRUE : null,
        gs.hookLogged ? "Loaded" : "Loads on next launcher restart");

    List<String[]> choices = new ArrayList<>();
    choices.add(new String[] {"", "Off (stock)"});
    for (GlobalSearchSettings.Candidate cand : GlobalSearchSettings.CANDIDATES) {
      if (GlobalSearchSettings.BUILTIN_PKG.equals(cand.pkg)
          || gs.installedCandidates.contains(cand.pkg)) {
        choices.add(new String[] {cand.pkg, cand.label});
      }
    }
    for (int i = 0; i < choices.size(); i += 2) {
      LinearLayout row = Views.actions(card);
      for (int j = i; j < Math.min(i + 2, choices.size()); j++) {
        String pkg = choices.get(j)[0];
        String label = choices.get(j)[1];
        boolean on = pkg.equals(gs.targetPkg);
        Runnable pick =
            () ->
                h.task(
                    "Saving Global Search redirect",
                    () -> repo.setTarget(pkg),
                    msg -> {
                      h.message(msg);
                      refresh.run();
                    });
        if (on) Views.primaryButton(row, "✓ " + label, pick);
        else Views.button(row, label, pick);
      }
    }
    Views.button(
        Views.actions(card),
        "Open Quick Search",
        () -> {
          Context ctx = card.getContext();
          Intent i = new Intent(ctx, QuickSearchActivity.class);
          i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION);
          ctx.startActivity(i);
        });
    Views.caption(
        card,
        "Ember Quick Search is built in—no extra app needed. You can also add the \"Quick Search\""
            + " Quick Settings tile from the notification shade.");
  }
}
