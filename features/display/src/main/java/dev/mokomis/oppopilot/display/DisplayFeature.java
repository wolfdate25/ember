// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.display;

import android.app.AlertDialog;
import android.content.Context;
import android.graphics.Typeface;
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
          "OPD2515 has a 1600-nit HDR panel and secure HEVC/DV decoders, but Netflix omits HDR"
              + " flags and disables the HEVC hardware codec gate.",
          "OPPO Pad Mini (OPD2515) has Widevine L1 on a locked bootloader, a 1600-nit HDR10/Dolby"
              + " Vision panel, and hardware c2.qti.hevc.decoder.secure / c2.qti.dv.decoder.secure"
              + " decoders. Netflix omits HDR flags for the China OPD2515 model and keeps its"
              + " server-side isHevcEnabled gate off even when HDR10 - HEVC is active.",
          "Inside Netflix's process only (through Vector), Ember can override Build/ro.product.*"
              + " identity fields to a Netflix HDR-certified model and independently enable"
              + " Netflix's HEVC hardware codec gate via structural DEX resolution while leaving"
              + " Widevine L1 and real MediaCodec checks untouched. No reboot needed.",
          "Requires Widevine L1 (keep the bootloader locked) and Netflix in Ember's Vector scope."
              + " The HEVC hardware codec toggle works with or without an HDR preset and requires"
              + " no sign-out or data clear. Switching HDR presets may require clearing Netflix app"
              + " data so Netflix requests a fresh ESN and deviceConfig.");

  public static final Fix SYSTEM_FONT =
      new Fix(
          "display.font",
          "System font",
          "ColorOS restricts custom Korean/Latin fonts to its Theme Store, and standard Magisk"
              + " font modules don't mount under temporary root.",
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
            "The Xposed framework that loads Ember's per-app refresh rate hook into the system"
                + " framework. Formerly called LSPosed.",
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
                : "Stock OPD2515 identity")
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

  private static void renderNetflixHdr(
      Context c,
      LinearLayout box,
      NetflixHdrRepository.Status st,
      NetflixHdrRepository repo,
      FeatureHost h,
      Runnable reload) {
    box.removeAllViews();
    Views.statusRow(
        box,
        "Active preset",
        st.enabled() ? Boolean.TRUE : null,
        NetflixHdrSettings.labelFor(st.presetId));
    Views.statusRow(
        box,
        "HEVC hardware codec",
        st.hevcEnabled ? Boolean.TRUE : null,
        st.hevcEnabled ? "Enabled (c2.qti.hevc.decoder.secure)" : "Off (Netflix default)");
    Views.statusRow(
        box,
        "Netflix app",
        st.netflixInstalled,
        st.netflixInstalled ? "Installed" : "Not installed");
    Views.statusRow(
        box,
        "Vector scope (Netflix)",
        st.inVectorScope == null ? null : st.vectorReady(),
        st.inVectorScope == null
            ? "Unknown"
            : st.vectorReady()
                ? "Ready"
                : !"enabled".equals(st.emberModule) ? "Ember off in Vector" : "Netflix not ticked");
    String drmLabel =
        st.cryptoProvider.isEmpty()
            ? "Not read yet (open Netflix once)"
            : st.cryptoProvider + (st.systemId.isEmpty() ? "" : " (ID " + st.systemId + ")");
    Views.statusRow(
        box,
        "Netflix Widevine",
        st.cryptoProvider.isEmpty() ? null : st.widevineL1(),
        drmLabel);
    Views.statusRow(
        box,
        "Server HDR flag",
        st.deviceConfig.isEmpty() ? null : st.hasHdrFlag(),
        st.deviceConfig.isEmpty()
            ? "Not read yet"
            : st.hasHdrFlag() ? "Present in deviceConfig" : "Absent in deviceConfig");
    if (!st.esnPrefix.isEmpty()) Views.caption(box, "Observed ESN: " + st.esnPrefix);
    if (!st.lastHookLine.isEmpty()) Views.caption(box, "Vector HDR log: " + st.lastHookLine);
    if (!st.lastHevcHookLine.isEmpty()) Views.caption(box, "Vector HEVC log: " + st.lastHevcHookLine);

    if (st.netflixInstalled && !st.vectorReady()) {
      Views.primaryButton(
          Views.actions(box),
          "Add Netflix to Vector scope",
          () ->
              h.task(
                  "Updating Vector scope",
                  repo::enableVectorScope,
                  msg -> {
                    h.message(msg);
                    reload.run();
                  }));
    }

    Views.heading(box, "HEVC hardware codec");
    Views.caption(
        box,
        "Lifts Netflix's server-side isHevcEnabled gate so OPD2515's secure HEVC Main10 decoder"
            + " appears in Supported Hardware Codecs and HEVC playback profiles. Works with or"
            + " without an HDR preset; no reboot or data clear needed.");
    LinearLayout hevcRow = Views.actions(box);
    boolean nextHevc = !st.hevcEnabled;
    Runnable toggleHevc =
        () ->
            h.task(
                nextHevc ? "Enabling Netflix HEVC" : "Disabling Netflix HEVC",
                () -> repo.setHevcEnabled(nextHevc),
                msg -> {
                  h.message(msg);
                  reload.run();
                });
    if (st.hevcEnabled) {
      Views.button(hevcRow, "Disable HEVC hardware codec", toggleHevc);
    } else {
      Views.primaryButton(hevcRow, "Enable HEVC hardware codec", toggleHevc);
    }

    Views.heading(box, "Device preset");
    Views.caption(
        box,
        "Applies only inside Netflix. No reboot needed—picking a preset stops Netflix so its next"
            + " launch uses the new identity.");

    // Off button on its own row, then presets in rows of 2 for readability.
    List<String[]> choices = new ArrayList<>();
    choices.add(new String[] {NetflixHdrSettings.OFF, "Off (stock)"});
    for (NetflixHdrSettings.Profile p : NetflixHdrSettings.PROFILES)
      choices.add(new String[] {p.id, p.label});

    for (int i = 0; i < choices.size(); i += 2) {
      LinearLayout row = Views.actions(box);
      for (int j = i; j < Math.min(i + 2, choices.size()); j++) {
        String id = choices.get(j)[0];
        String label = choices.get(j)[1];
        boolean selected = id.equals(st.presetId);
        Runnable pick =
            () ->
                h.task(
                    "Saving Netflix HDR preset",
                    () -> repo.setPreset(id),
                    msg -> {
                      h.message(msg);
                      reload.run();
                    });
        if (selected) Views.primaryButton(row, "✓ " + label, pick);
        else Views.button(row, label, pick);
      }
    }

    NetflixHdrSettings.Profile active = NetflixHdrSettings.profileFor(st.presetId);
    if (active != null) {
      Views.caption(
          box,
          active.label
              + ": "
              + active.manufacturer
              + " / "
              + active.model
              + " ("
              + active.device
              + ") — "
              + active.note
              + ".");
    }

    if (st.netflixInstalled) {
      LinearLayout footer = Views.actions(box);
      Views.dangerButton(
          footer,
          "Clear Netflix data",
          () ->
              new AlertDialog.Builder(c)
                  .setTitle("Clear Netflix data?")
                  .setMessage(
                      "This signs you out of Netflix and clears downloads so Netflix generates a"
                          + " fresh ESN and downloads a new deviceConfig with the selected preset.")
                  .setPositiveButton(
                      "Clear data",
                      (d, w) ->
                          h.task(
                              "Clearing Netflix data",
                              repo::clearNetflixData,
                              msg -> {
                                h.message(msg);
                                reload.run();
                              }))
                  .setNegativeButton("Cancel", null)
                  .show());
    }
  }

  private static final class PendingFont {
    PickedFile picked;
    FontInspector.Info info;
    String scope = FontInspector.SCOPE_ALL;
    String error;
  }

  private static void renderSystemFont(
      Context c,
      LinearLayout box,
      SystemFontRepository.Status st,
      PendingFont pending,
      SystemFontRepository repo,
      FeatureHost h,
      Runnable reload) {
    box.removeAllViews();
    Views.statusRow(
        box,
        "Current state",
        st.mounted() ? Boolean.TRUE : null,
        st.mounted() ? "Mounted (" + st.activeMountCount + " files)" : "Stock");
    if (st.hasSavedFont && !st.savedName.isEmpty()) {
      Views.statusRow(
          box,
          "Saved font",
          st.mounted() ? Boolean.TRUE : null,
          st.savedName + " · " + FontInspector.scopeLabel(st.savedScope));
      if (!st.savedSummary.isEmpty()) Views.caption(box, st.savedSummary);
      Views.statusRow(
          box,
          "Auto-apply on cold boot",
          st.bootEnabled ? Boolean.TRUE : Boolean.FALSE,
          st.bootEnabled ? "ON (permanent root)" : "OFF (stock on cold reboot)");
    }
    if (st.bootPending) {
      Views.callout(
          box,
          Views.Tone.WARNING,
          "Cold-boot verification marker present",
          "A previous cold-boot font mount has not cleared its completion marker yet. If a boot"
              + " fails, the next cold boot skips custom fonts automatically.");
    }
    if (st.lastStatus.startsWith("error:")) {
      Views.callout(box, Views.Tone.DANGER, "Last font operation failed", st.lastStatus);
    }

    if (pending.error != null) {
      Views.callout(box, Views.Tone.WARNING, "Font file not usable", pending.error);
    }

    if (pending.picked != null && pending.info != null) {
      Views.heading(box, "Selected: " + pending.picked.displayName);
      Views.caption(box, pending.info.summary());
      TextView preview = Views.output(box, "다람쥐 헌 쳇바퀴에 타고파\nThe quick brown fox jumps 0123456789");
      preview.setTextSize(Views.HEADING);
      try {
        Typeface tf = Typeface.createFromFile(pending.picked.file);
        preview.setTypeface(tf);
      } catch (Throwable ignored) {
      }

      Views.caption(box, "Apply scope:");
      LinearLayout scopeRow = Views.actions(box);
      for (String sc :
          new String[] {
            FontInspector.SCOPE_ALL, FontInspector.SCOPE_KOREAN, FontInspector.SCOPE_LATIN
          }) {
        boolean on = sc.equals(pending.scope);
        String label = FontInspector.scopeLabel(sc);
        Runnable pickScope =
            () -> {
              pending.scope = sc;
              renderSystemFont(c, box, st, pending, repo, h, reload);
            };
        if (on) Views.primaryButton(scopeRow, "✓ " + label, pickScope);
        else Views.button(scopeRow, label, pickScope);
      }
    }

    LinearLayout row = Views.actions(box);
    Views.button(
        row,
        pending.picked == null ? "Choose font (.ttf / .otf)" : "Choose another font",
        () ->
            h.pickFile(
                picked -> {
                  pending.picked = picked;
                  pending.info = null;
                  pending.error = null;
                  try {
                    FontInspector.Info info = FontInspector.inspect(picked.file);
                    pending.info = info;
                    if (info.hasKorean && info.hasLatin) pending.scope = FontInspector.SCOPE_ALL;
                    else if (info.hasKorean) pending.scope = FontInspector.SCOPE_KOREAN;
                    else if (info.hasLatin) pending.scope = FontInspector.SCOPE_LATIN;
                  } catch (Exception e) {
                    pending.error = e.getMessage() == null ? e.toString() : e.getMessage();
                  }
                  renderSystemFont(c, box, st, pending, repo, h, reload);
                }));

    if (pending.picked != null && pending.info != null) {
      Views.primaryButton(
          row,
          "Apply font",
          () -> {
            try {
              FontInspector.checkCompatibility(pending.info, pending.scope);
            } catch (IllegalArgumentException e) {
              h.message(e.getMessage());
              return;
            }
            h.confirm(
                "Apply system font?",
                "Mount "
                    + pending.picked.displayName
                    + " ("
                    + FontInspector.scopeLabel(pending.scope)
                    + ") over system fonts without modifying /system.\n\n"
                    + "A soft reboot is required to load the new font. Test it before enabling"
                    + " cold-boot auto-apply (permanent root). On temporary root, a cold reboot"
                    + " always restores stock fonts.",
                "Apply",
                () ->
                    h.task(
                        "Mounting system font",
                        () ->
                            repo.apply(
                                pending.picked.file,
                                pending.picked.displayName,
                                pending.info,
                                pending.scope),
                        msg -> {
                          h.message(msg);
                          h.softRebootPending("System font");
                          reload.run();
                        }));
          });
    } else if (st.hasSavedFont && !st.mounted()) {
      Views.primaryButton(
          row,
          "Re-apply saved font",
          () ->
              h.task(
                  "Re-mounting saved font",
                  repo::reapplySaved,
                  msg -> {
                    h.message(msg);
                    h.softRebootPending("System font");
                    reload.run();
                  }));
    }

    if (st.hasSavedFont) {
      LinearLayout bootRow = Views.actions(box);
      boolean enableBoot = !st.bootEnabled;
      Views.button(
          bootRow,
          enableBoot ? "Enable cold-boot auto-apply…" : "Disable cold-boot auto-apply…",
          () ->
              h.confirm(
                  enableBoot
                      ? "Auto-apply font on cold boot?"
                      : "Disable cold-boot font auto-apply?",
                  enableBoot
                      ? "Installs a post-fs-data.d helper for permanent KernelSU root so this"
                          + " verified font persists across cold reboots. Guarded by a boot-failure"
                          + " tripwire that auto-disables if a boot does not complete. Has no"
                          + " effect on temporary root."
                      : "Removes the post-fs-data.d helper. Future cold reboots will start with"
                          + " stock fonts until you re-apply.",
                  enableBoot ? "Enable" : "Disable",
                  () ->
                      h.task(
                          enableBoot
                              ? "Enabling cold-boot font auto-apply"
                              : "Disabling cold-boot font auto-apply",
                          () -> repo.setBootPersistence(enableBoot),
                          msg -> {
                            h.message(msg);
                            reload.run();
                          })));
    }

    if (st.mounted() || st.hasSavedFont) {
      LinearLayout restoreRow = Views.actions(box);
      Views.dangerButton(
          restoreRow,
          "Restore stock font",
          () ->
              h.confirm(
                  "Restore stock font?",
                  "Unmounts custom font bindings and clears the saved font copy. Soft reboot"
                      + " afterwards to return every app to stock fonts.",
                  "Restore",
                  () ->
                      h.task(
                          "Restoring stock font",
                          () -> repo.restore(true),
                          msg -> {
                            pending.picked = null;
                            pending.info = null;
                            pending.error = null;
                            h.message(msg);
                            h.softRebootPending("Stock font");
                            reload.run();
                          })));
    }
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
    PendingFont pendingFont = new PendingFont();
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
                st -> renderNetflixHdr(c, netflixState, st, netflixRepo, h, readAll[0]));
    Runnable reloadFont =
        () ->
            h.load(
                "Reading system font state",
                fontRepo::read,
                st -> renderSystemFont(c, fontState, st, pendingFont, fontRepo, h, readAll[0]));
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
                  renderNetflixHdr(c, netflixState, snap.netflix, netflixRepo, h, reloadNetflix);
                  renderSystemFont(c, fontState, snap.font, pendingFont, fontRepo, h, reloadFont);
                });
    readAll[0].run();
    return Views.scroll(l);
  }
}
