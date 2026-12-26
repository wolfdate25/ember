// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.display;

import android.content.Context;
import android.view.View;
import android.widget.*;
import dev.mokomis.oppopilot.core.*;
import java.util.*;

public final class DisplayFeature implements Feature {
  public static final Fix REFRESH =
      new Fix(
          "display.refresh",
          "Per-app refresh rate",
          "ColorOS picks each app's refresh rate itself, and there's no setting to choose it per"
              + " app.",
          "The panel can run at 60, 120 or 144 Hz, but ColorOS's display service decides the rate"
              + " for each app on its own. Games and streaming apps can end up at a lower rate"
              + " than the panel supports, or switch rates unexpectedly, and ColorOS has no"
              + " per-app control.",
          "A small hook loaded into Android's system framework (through Vector) reads the rate you"
              + " pick for each app and requests that display mode while the app is in the"
              + " foreground. Choices are stored in the same system properties the older Refresh"
              + " Manager used, so existing choices carry over.",
          "Needs Zygisk Next and Vector, with Ember enabled for System Framework, and a KernelSU"
              + " soft reboot. Never enable the old Refresh Manager hook at the same time. This sets the"
              + " screen's refresh rate, not the frame rate the app renders.");

  public static final Fix NETFLIX_HDR =
      new Fix(
          "display.netflix_hdr",
          "Netflix HDR10 / Dolby Vision & HEVC",
          "OPPO Pad Mini has a 1600-nit HDR panel and secure HEVC/DV decoders, but Netflix omits"
              + " HDR flags and disables the HEVC hardware codec gate.",
          "OPPO Pad Mini (OPD2515 / OPD2516) has Widevine L1 on a locked bootloader, a 1600-nit"
              + " HDR10/Dolby Vision panel, and hardware c2.qti.hevc.decoder.secure /"
              + " c2.qti.dv.decoder.secure decoders. Netflix omits HDR flags for this model and"
              + " keeps its server-side isHevcEnabled gate off even when HDR10 - HEVC is active.",
          "Inside Netflix's process only (through Vector), Ember can override Build/ro.product.*"
              + " identity fields to a Netflix HDR-certified model and independently enable"
              + " Netflix's HEVC hardware codec gate via structural DEX resolution while leaving"
              + " Widevine L1 and real MediaCodec checks untouched. No reboot needed.",
          "Requires Widevine L1 (keep the bootloader locked), Zygisk Next and Vector installed,"
              + " and Netflix in Ember's Vector scope. The HEVC hardware codec toggle works with or"
              + " without an HDR preset and requires no sign-out or data clear. Switching HDR"
              + " presets may require clearing Netflix app data so Netflix requests a fresh ESN"
              + " and deviceConfig.");

  public static final Fix SYSTEM_FONT =
      new Fix(
          "display.font",
          "System font",
          "ColorOS restricts custom Korean/Latin fonts, and standard Magisk font modules don't"
              + " mount under temporary root.",
          "ColorOS 17 maps Korean text to NotoSansCJK-Regular.ttc (index 1) across four font XML"
              + " files and uses Roboto/SysSans for Latin text. Replacing NotoSansCJK directly with"
              + " a single TTF breaks Korean glyphs, and early-boot overlay modules don't run when"
              + " KernelSU is late-loaded.",
          "Ember inspects the chosen .ttf/.otf file (format, variable axes and Korean/Latin"
              + " coverage), patches copies of the stock font XMLs cleanly (preserving emoji,"
              + " Japanese, Chinese and serif fallbacks), and bind-mounts them over /system without"
              + " modifying any read-only partition. A single soft reboot applies it system-wide.",
          "Leaves /system untouched (safe for Widevine L1 and OTA). Temporary root always returns"
              + " to stock fonts after a cold reboot (use Re-apply saved font after re-rooting)."
              + " Permanent root users can optionally enable cold-boot auto-apply once verified,"
              + " protected by an automatic boot-failure tripwire.");

  public String id() {
    return "display";
  }

  public String title() {
    return "Display";
  }

  public String description() {
    return "Per-app refresh rate, Netflix HDR & HEVC, system font and animation speed.";
  }

  public int icon() {
    return R.drawable.op_ic_feature_display;
  }

  public List<Fix> fixes() {
    return Arrays.asList(REFRESH, NETFLIX_HDR, SYSTEM_FONT);
  }

  public List<Requirement> requirements() {
    return Arrays.asList(
        new Requirement(
            "display.zygisknext",
            false,
            "Zygisk Next",
            "Lets modules such as Vector load code into Android's system processes. KernelSU"
                + " doesn't include this itself.",
            "Tap Download Zygisk Next and save the zip.\n"
                + "Tap Open KernelSU, go to Modules → Install from storage and pick the zip.\n"
                + "Soft reboot when KernelSU asks, then open Ember again.",
            "Download Zygisk Next",
            "https://github.com/Dr-TSNG/ZygiskNext/releases",
            "me.weishu.kernelsu",
            (c, root) -> Requirement.module(root, "zygisksu", "Zygisk Next")),
        new Requirement(
            "display.vector",
            false,
            "Vector",
            "The Xposed framework that loads Ember's hooks (per-app refresh rate, finer media"
                + " volume, Volume-Up disable, stylus VRR/UAH, Netflix HDR/HEVC, and China-ROM"
                + " Google/Theme Store hooks). Formerly called LSPosed.",
            "Tap Download Vector and save the release zip.\n"
                + "Tap Open KernelSU, go to Modules → Install from storage and pick the zip.\n"
                + "Soft reboot, then open Ember again. Vector has no app icon: its settings open from"
                + " the Vector notification it shows after the soft reboot.",
            "Download Vector",
            "https://github.com/JingMatrix/Vector/releases",
            "me.weishu.kernelsu",
            (c, root) -> Requirement.module(root, "zygisk_vector", "Vector")),
        new Requirement(
            "display.hook",
            false,
            "Ember turned on in Vector",
            "Vector only loads modules you turn on, and only into the processes you choose.",
            "Tap Show Vector's notification, then tap the Vector notification to open its"
                + " settings. If there isn't one, soft reboot once after installing Vector.\n"
                + "Go to Modules → Ember, turn it on and tick System Framework (and System UI, System"
                + " Launcher and Google if you use Google Integrations).\n"
                + "If OPD2515 Refresh Manager is listed there, turn it off.\n"
                + "Do a soft reboot (Ember's side bar, or KernelSU → Reboot → Soft reboot), then open"
                + " Ember again.",
            null,
            null,
            null,
            "Show Vector's notification",
            // Vector has no launcher icon; its settings only open from its notification.
            (c, root) -> root.run(Shell.guard() + "cmd statusbar expand-notifications\n"),
            (c, root) -> new DisplayRepository(root).hookStatus()));
  }

  public List<DashboardControl> dashboard(Context c, FeatureHost h) throws Exception {
    String netflixProps =
        h.root()
            .run(
                Shell.guard()
                    + "getprop "
                    + NetflixHdrSettings.PROP
                    + " 2>/dev/null || true\n"
                    + "echo '@@hevc'\n"
                    + "getprop "
                    + NetflixHdrSettings.HEVC_PROP
                    + " 2>/dev/null || true\n");
    String[] netflixParts = netflixProps.split("@@hevc", 2);
    String presetId = NetflixHdrSettings.normalize(netflixParts[0]);
    boolean presetOn = !NetflixHdrSettings.OFF.equals(presetId);
    boolean hevcOn = netflixParts.length > 1 && NetflixHdrSettings.hevcEnabled(netflixParts[1]);
    boolean netflixOn = presetOn || hevcOn;
    String netflixDetail =
        (presetOn
                ? "Spoofing as " + NetflixHdrSettings.labelFor(presetId)
                : "Stock device identity")
            + (hevcOn ? " · HEVC HW codec ON" : "");
    String netflixStatus =
        presetOn && hevcOn
            ? "HDR preset + HEVC active"
            : presetOn
                ? "HDR preset active"
                : hevcOn ? "HEVC HW codec active" : "Off";

    SystemFontRepository.Status font =
        new SystemFontRepository(h.root(), new AndroidAssets(c)).read();
    String fontDetail;
    String fontStatus;
    if (font.mounted()) {
      fontDetail =
          (font.savedName.isEmpty() ? "Custom font" : font.savedName)
              + " ("
              + FontInspector.scopeLabel(font.savedScope)
              + ")";
      fontStatus =
          font.activeMountCount
              + " files mounted · cold-boot "
              + (font.bootEnabled ? "ON" : "OFF");
    } else if (font.hasSavedFont && !font.savedName.isEmpty()) {
      fontDetail = "Stock active; saved font ready: " + font.savedName;
      fontStatus = "Open Display to re-apply saved font";
    } else {
      fontDetail = "Stock ColorOS fonts";
      fontStatus = "No custom font staged";
    }

    return Arrays.asList(
        DashboardControl.link(
                "Per-app refresh rate", "Adaptive, 60, 120 or 144 Hz, chosen per app.", "apps")
            .fixes(REFRESH),
        new DashboardControl(
                "Netflix HDR & HEVC",
                netflixDetail,
                netflixStatus,
                netflixOn,
                "display",
                "",
                "",
                null)
            .fixes(NETFLIX_HDR),
        new DashboardControl(
                "System font", fontDetail, fontStatus, font.mounted(), "display", "", "", null)
            .fixes(SYSTEM_FONT));
  }

  private static void renderAnimation(
      LinearLayout box, Map<String, String> scales, DisplayRepository repo, FeatureHost h, Runnable reload) {
    box.removeAllViews();
    Set<String> distinct = new HashSet<>();
    for (String v : scales.values()) distinct.add(String.valueOf(Float.parseFloat(v)));
    String current = distinct.size() == 1 ? scales.values().iterator().next() : null;
    Views.statusRow(
        box,
        "Current scale",
        null,
        current == null ? "Mixed: " + String.join(" / ", scales.values()) : current + "×");
    LinearLayout row = Views.actions(box);
    for (String scale : DisplayRepository.ANIMATION_SCALES) {
      boolean on = current != null && Float.parseFloat(current) == Float.parseFloat(scale);
      String label = scale.equals("0") ? "Off" : scale + "×";
      Runnable pick =
          () ->
              h.task(
                  "Setting animation speed",
                  () -> repo.setAnimationScale(scale),
                  r -> {
                    h.message(r);
                    reload.run();
                  });
      if (on) Views.primaryButton(row, "✓ " + label, pick);
      else Views.button(row, label, pick);
    }
    Views.caption(
        box,
        "At 0.25× or lower the Circle to Search hold animation finishes early; set Hold time on"
            + " Google Integrations to match.");
  }

  private static final class DisplaySnapshot {
    final String inspect;
    final Map<String, String> scales;
    final NetflixHdrRepository.Status netflix;
    final SystemFontRepository.Status font;

    DisplaySnapshot(
        String inspect,
        Map<String, String> scales,
        NetflixHdrRepository.Status netflix,
        SystemFontRepository.Status font) {
      this.inspect = inspect;
      this.scales = scales;
      this.netflix = netflix;
      this.font = font;
    }
  }

  public View createPage(Context c, FeatureHost h) {
    LinearLayout l = Views.page(c);
    DisplayRepository repo = new DisplayRepository(h.root());
    NetflixHdrRepository netflixRepo = new NetflixHdrRepository(h.root());
    SystemFontRepository fontRepo = new SystemFontRepository(h.root(), new AndroidAssets(c));
    SystemFontCard.PendingFont pendingFont = new SystemFontCard.PendingFont();
    TextView[] status = new TextView[1];
    Runnable[] readAll = new Runnable[1];

    Views.header(l, title(), description(), () -> {
      if (readAll[0] != null) readAll[0].run();
    });
    LinearLayout card = Views.fixCard(l, REFRESH);
    Views.primaryButton(Views.actions(card), "Choose apps", () -> h.openFeature("apps"));

    LinearLayout netflixCard = Views.fixCard(l, NETFLIX_HDR);
    LinearLayout netflixState = new LinearLayout(c);
    netflixState.setOrientation(LinearLayout.VERTICAL);
    netflixCard.addView(netflixState);

    LinearLayout fontCard = Views.fixCard(l, SYSTEM_FONT);
    LinearLayout fontState = new LinearLayout(c);
    fontState.setOrientation(LinearLayout.VERTICAL);
    fontCard.addView(fontState);

    LinearLayout setup = Views.card(l);
    Views.title(setup, "One-time setup");
    Views.body(
        setup,
        "1.  In Vector, turn off OPD2515 Refresh Manager if it's installed.\n"
            + "2.  Turn on Ember with System Framework in its scope (Google Integrations adds more).\n"
            + "3.  Soft reboot when convenient, then open an app you've set and check its rate.");
    Views.callout(
        setup,
        Views.Tone.WARNING,
        null,
        "Never run both refresh hooks together. Ember doesn't change Vector's settings or"
            + " reboot for you; soft reboot from the side bar when you're ready.");

    LinearLayout anim = Views.card(l);
    Views.title(anim, "Animation speed");
    Views.body(
        anim,
        "Android's window, transition and animator scales (also in Developer options). Lower is"
            + " snappier. Applies straight away, no soft reboot. ColorOS can reset them when some"
            + " display or performance settings change; check here if animations slow down again.");
    LinearLayout animState = new LinearLayout(c);
    animState.setOrientation(LinearLayout.VERTICAL);
    anim.addView(animState);

    LinearLayout state = Views.card(l);
    Views.title(state, "What's running now");
    Views.body(
        state,
        "Installed modules and the display's current mode. A module being present doesn't prove"
            + " the hook loaded; compare the active rate with an app you've set.");
    status[0] = Views.output(state, "Not read yet.");

    Runnable reloadNetflix =
        () ->
            h.load(
                "Reading Netflix HDR state",
                netflixRepo::read,
                st -> NetflixHdrCard.render(c, netflixState, st, netflixRepo, h, readAll[0]));
    Runnable reloadFont =
        () ->
            h.load(
                "Reading system font state",
                fontRepo::read,
                st -> SystemFontCard.render(c, fontState, st, pendingFont, fontRepo, h, readAll[0]));
    Runnable reloadAnim =
        () ->
            h.load(
                "Reading animation speed",
                repo::animationScales,
                scales -> renderAnimation(animState, scales, repo, h, readAll[0]));

    readAll[0] =
        () ->
            h.load(
                "Reading display state",
                () ->
                    new DisplaySnapshot(
                        repo.inspect(), repo.animationScales(), netflixRepo.read(), fontRepo.read()),
                snap -> {
                  status[0].setText(snap.inspect.trim());
                  renderAnimation(animState, snap.scales, repo, h, reloadAnim);
                  NetflixHdrCard.render(c, netflixState, snap.netflix, netflixRepo, h, reloadNetflix);
                  SystemFontCard.render(c, fontState, snap.font, pendingFont, fontRepo, h, reloadFont);
                });
    readAll[0].run();
    return Views.scroll(l);
  }
}
