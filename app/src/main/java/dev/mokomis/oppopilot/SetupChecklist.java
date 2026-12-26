// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.*;
import android.content.res.ColorStateList;
import android.net.Uri;
import android.os.Build;
import android.view.*;
import android.widget.*;
import dev.mokomis.oppopilot.core.*;
import dev.mokomis.oppopilot.core.R.color;
import dev.mokomis.oppopilot.core.CheckResult.State;
import java.util.*;
import java.util.concurrent.Executor;

/**
 * First-start checklist: confirms root, KernelSU and each feature's prerequisites with read-only
 * checks, ticks what is ready, marks what isn't with directions, and waits for Proceed.
 */
final class SetupChecklist {
  private static final String PREFS = "ui", DONE = "setup.v1";
  private static final String KERNELSU = "me.weishu.kernelsu";
  /** Root-manager app packages Ember can see by name (others of the family are found via ksud). */
  private static final String[] MANAGERS = {"me.weishu.kernelsu", "com.rifsxd.ksunext"};

  static boolean needed(Context c) {
    return !c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean(DONE, false);
  }

  private static void markDone(Context c) {
    c.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putBoolean(DONE, true).apply();
  }

  /** ColorOS version such as "V16.1.0", or "" when it can't be read. Needs no root. */
  private static String colorOs() {
    try {
      Process p = new ProcessBuilder("getprop", "ro.build.version.oplusrom").start();
      try (java.io.BufferedReader in =
          new java.io.BufferedReader(new java.io.InputStreamReader(p.getInputStream()))) {
        String line = in.readLine();
        return line == null ? "" : line.trim();
      } finally {
        p.destroy();
      }
    } catch (Exception e) {
      return "";
    }
  }

  /** Base requirements every feature depends on, in the order they must be satisfied. */
  static List<Requirement> base() {
    return Arrays.asList(
        new Requirement(
            "setup.device",
            true,
            "Supported tablet",
            "Ember's fixes target one exact tablet and firmware; on anything else they could do"
                + " harm, so they refuse to run.",
            "For now Ember only supports the OPPO Pad Mini ("
                + Firmware.SUPPORTED_MODELS_TEXT
                + ") on "
                + Firmware.SUPPORTED_TEXT
                + ". Other ColorOS versions haven't been tested.",
            null,
            null,
            null,
            (c, root) -> {
              String rom = colorOs();
              String os =
                  (rom.isEmpty() ? "" : "ColorOS " + rom.replaceFirst("^V", "") + " / ")
                      + "Android "
                      + Build.VERSION.RELEASE;
              Firmware.Variant variant = Firmware.variant(Build.MODEL);
              if (variant == null || !Firmware.supportedSdk(Build.VERSION.SDK_INT))
                return CheckResult.missing(
                    "This is " + Build.MANUFACTURER + " " + Build.MODEL + " on " + os + ".");
              String tabletLabel =
                  "OPPO Pad Mini (" + variant.model + " · " + variant.label + ")";
              // Same rule as Shell.guard(), which makes every root operation refuse to run.
              if (rom.isEmpty())
                return CheckResult.missing(
                    tabletLabel
                        + " on "
                        + os
                        + ", but it doesn't report a ColorOS version. Ember only supports "
                        + Firmware.SUPPORTED_TEXT
                        + " for now.");
              if (!Firmware.supported(Build.VERSION.SDK_INT, rom))
                return CheckResult.missing(
                    "This tablet runs "
                        + os
                        + ". Ember only supports "
                        + Firmware.SUPPORTED_TEXT
                        + " for now.");
              return CheckResult.met(tabletLabel + " on " + os + ".");
            }),
        new Requirement(
            "setup.build",
            false,
            "Tested firmware build and kernel",
            "Every fix runs on ColorOS 17. Only the custom Wi-Fi driver is tied to one build: its"
                + " patch is matched to that build's driver. On another build Ember works out the"
                + " patch from your own driver, and skips it if the driver's shape has changed.",
            "Tested build: "
                + Firmware.testedBuildsText()
                + ".\n"
                + "Other ColorOS 17 builds (such as 17.0.0.103) have not been tested on this fork."
                + " This item is informational, so you can proceed.",
            null,
            null,
            null,
            (c, root) -> {
              String build = Build.DISPLAY, kernel = System.getProperty("os.version", "");
              return Firmware.testedBuild(build, kernel)
                  ? CheckResult.met(build + ", kernel " + kernel + ".")
                  : CheckResult.unknown(
                      "This tablet runs " + build + ", kernel " + kernel + ". Not the tested build;"
                          + " only the custom Wi-Fi driver is affected.");
            }),
        new Requirement(
            "setup.manager",
            false,
            "Kernel-level root manager",
            "Ember needs root from a KernelSU-based manager: KernelSU, KernelSU Next, SukiSU Ultra,"
                + " SukiSU Nova, BakaSU, YukiSU or FinaSU. Works with both permanent (patched"
                + " init_boot) and temporary (Shark-en) KernelSU root.",
            "If you don't have one, install a KernelSU-based manager and obtain permanent or"
                + " temporary root (e.g. Shark-en for temporary root).\n"
                + "Then grant Ember root in the next step. The list checks again by itself.",
            "Download Shark-en",
            "https://github.com/kpgc10kai/Shark-en",
            KERNELSU,
            (c, root) -> {
              // Managers we can see by name (KernelSU, KernelSU Next). Others of the family
              // aren't visible by package; all of them install ksud, checked with root below.
              for (String pkg : MANAGERS) {
                try {
                  android.content.pm.PackageInfo info = c.getPackageManager().getPackageInfo(pkg, 0);
                  return CheckResult.met("Root manager installed: " + pkg + " " + info.versionName + ".");
                } catch (android.content.pm.PackageManager.NameNotFoundException ignored) {
                }
              }
              try {
                String out = root.run("[ -e /data/adb/ksud ] && echo yes || echo no\n").trim();
                return out.endsWith("yes")
                    ? CheckResult.met("A KernelSU-based root manager is active.")
                    : CheckResult.missing(
                        "No KernelSU-based root manager found. Install one and temp-root with Shark-en.");
              } catch (Exception e) {
                // Other forks aren't visible before root; the Root access check below is the gate.
                return CheckResult.unknown(
                    "Confirmed once you grant Ember root below. If you don't have a manager yet,"
                        + " install one and temp-root with Shark-en.");
              }
            }),
        new Requirement(
            "setup.root",
            true,
            "Root access for Ember",
            "Every fix changes system files or settings that only root can touch. KernelSU hides"
                + " root from apps until you allow them.",
            "Tap Open KernelSU and go to Superuser.\n"
                + "Find Ember in the list and turn it on.\n"
                + "Come back to Ember. The list checks again by itself.",
            null,
            null,
            KERNELSU,
            (c, root) -> {
              try {
                String id = root.run(Shell.guard() + "id -u\n").trim();
                return id.equals("0")
                    ? CheckResult.met("Ember can run commands as root.")
                    : CheckResult.missing("Root commands run as user " + id + ", not root.");
              } catch (Exception e) {
                return CheckResult.missing("Ember hasn't been given root access.");
              }
            }),
        new Requirement(
            "setup.kernelsu.active",
            true,
            "KernelSU-based root provider",
            "Ember's soft reboot, startup helpers and Wi-Fi configuration use KernelSU's own tool"
                + " (ksud), so the root must come from KernelSU or a compatible fork — not Magisk,"
                + " APatch or another solution.",
            "Root this tablet with KernelSU or a compatible fork (KernelSU Next, SukiSU, and the"
                + " like). Check the manager's home screen: it should say it's working.",
            null,
            null,
            KERNELSU,
            (c, root) -> {
              String out;
              try {
                // ksud lives at /data/adb/ksud on current KernelSU and its forks; older/alternate
                // layouts keep it under /data/adb/ksu/bin. Accept either so forks don't fail here.
                out =
                    root.run(
                        Shell.guard()
                            + "if [ -e /data/adb/ksud ] || [ -x /data/adb/ksu/bin/ksud ]; then echo"
                            + " yes; else echo no; fi\n");
              } catch (Exception e) {
                return CheckResult.unknown("Can't check until Ember has root access.");
              }
              if (!out.trim().equals("yes"))
                return CheckResult.missing(
                    "Root works, but KernelSU's tool (ksud) wasn't found — Ember needs KernelSU or"
                        + " a compatible fork.");
              RootMode.Info mode = RootMode.detect(root);
              try {
                VectorCli.prefetch(root);
              } catch (Exception ignored) {
              }
              return CheckResult.met(mode.summary());
            }));
  }

  private final Activity a;
  private final RootExecutor root;
  private final Executor worker;
  private final Runnable proceed;
  private final List<Item> items = new ArrayList<>();
  private final LinearLayout list;
  private TextView summary;
  private Button again, go;
  private boolean running, away;

  private static final class Item {
    final Requirement requirement;
    final String group;
    LinearLayout row;
    CheckResult result;

    Item(Requirement requirement, String group) {
      this.requirement = requirement;
      this.group = group;
    }
  }

  SetupChecklist(
      Activity a, RootExecutor root, Executor worker, List<Feature> features, Runnable proceed) {
    this.a = a;
    this.root = root;
    this.worker = worker;
    this.proceed = proceed;
    for (Requirement r : base()) items.add(new Item(r, null));
    for (Feature f : features)
      for (Requirement r : f.requirements()) items.add(new Item(r, f.title()));
    list = Views.page(a);
  }

  View view() {
    LinearLayout screen = new LinearLayout(a);
    screen.setOrientation(LinearLayout.VERTICAL);

    LinearLayout brand = new LinearLayout(a);
    brand.setGravity(Gravity.CENTER_VERTICAL);
    ImageView logo = new ImageView(a);
    logo.setImageResource(R.drawable.ic_ember);
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Views.dp(a, 44), Views.dp(a, 44));
    lp.setMargins(0, 0, Views.dp(a, 14), 0);
    brand.addView(logo, lp);
    TextView name = new TextView(a);
    name.setText("Ember");
    name.setTextSize(Views.TITLE);
    name.setTypeface(Views.medium());
    name.setTextColor(a.getColor(color.op_text));
    brand.addView(name);
    LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
    bp.setMargins(0, 0, 0, Views.dp(a, 20));
    list.addView(brand, bp);
    Views.header(
        list,
        "Before you start",
        "Ember needs a few things in place before its fixes can work. This only looks; nothing on"
            + " your tablet is changed.",
        null);

    String group = "";
    LinearLayout card = null;
    for (Item item : items) {
      String g = item.group == null ? "Required" : "Optional · for " + item.group;
      if (!g.equals(group)) {
        group = g;
        Views.overline(list, g).setPadding(Views.dp(a, 4), Views.dp(a, 8), 0, Views.dp(a, 8));
        if (item.group != null)
          Views.caption(list, "Only needed if you want to use " + item.group + ". You can skip it.")
              .setPadding(Views.dp(a, 4), 0, 0, Views.dp(a, 8));
        card = Views.card(list);
        card.setPadding(Views.dp(a, 18), Views.dp(a, 6), Views.dp(a, 18), Views.dp(a, 6));
      } else {
        Views.divider(card);
      }
      item.row = new LinearLayout(a);
      item.row.setOrientation(LinearLayout.VERTICAL);
      card.addView(item.row);
      render(item);
    }
    ScrollView scroll = (ScrollView) Views.scroll(list);
    screen.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));

    View edge = new View(a);
    edge.setBackgroundColor(a.getColor(color.op_outline));
    screen.addView(edge, new LinearLayout.LayoutParams(-1, Math.max(1, Views.dp(a, 1))));
    LinearLayout bar = new LinearLayout(a);
    bar.setOrientation(LinearLayout.VERTICAL);
    bar.setBackgroundColor(a.getColor(color.op_surface));
    bar.setPadding(Views.dp(a, 16), Views.dp(a, 10), Views.dp(a, 16), Views.dp(a, 12));
    summary = Views.caption(bar, "");
    summary.setGravity(Gravity.CENTER_HORIZONTAL);
    summary.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    LinearLayout buttons = new LinearLayout(a);
    buttons.setOrientation(LinearLayout.HORIZONTAL);
    bar.addView(buttons);
    again = Views.button(buttons, "Check again", this::check);
    go = Views.primaryButton(buttons, "Proceed", this::proceed);
    screen.addView(bar, new LinearLayout.LayoutParams(-1, -2));
    check();
    return screen;
  }

  private void check() {
    if (running) return;
    running = true;
    again.setEnabled(false);
    go.setEnabled(false);
    again.setAlpha(0.5f);
    go.setAlpha(0.5f);
    for (Item item : items) {
      item.result = null;
      render(item);
    }
    summary.setText("Checking…");
    Context app = a;
    VectorCli.invalidate(root);
    worker.execute(
        () -> {
          for (Item item : items) {
            CheckResult r = item.requirement.evaluate(app, root);
            a.runOnUiThread(
                () -> {
                  if (a.isDestroyed()) return;
                  item.result = r;
                  render(item);
                });
          }
          a.runOnUiThread(
              () -> {
                if (a.isDestroyed()) return;
                running = false;
                again.setEnabled(true);
                go.setEnabled(true);
                again.setAlpha(1f);
                go.setAlpha(1f);
                updateSummary();
              });
        });
  }

  private int missingRequired() {
    int n = 0;
    for (Item item : items)
      if (item.requirement.required && (item.result == null || item.result.state != State.MET))
        n++;
    return n;
  }

  private void updateSummary() {
    int required = 0, ready = 0, optionalOpen = 0;
    for (Item item : items) {
      boolean met = item.result != null && item.result.state == State.MET;
      if (item.requirement.required) {
        required++;
        if (met) ready++;
      } else if (!met) optionalOpen++;
    }
    summary.setText(
        ready
            + " of "
            + required
            + " required items ready"
            + (optionalOpen > 0 ? " · " + optionalOpen + " optional items not ready" : ""));
    summary.setTextColor(
        a.getColor(ready == required ? color.op_success : color.op_text_secondary));
  }

  private void render(Item item) {
    LinearLayout row = item.row;
    row.removeAllViews();
    Requirement req = item.requirement;
    CheckResult r = item.result;

    LinearLayout top = new LinearLayout(a);
    top.setGravity(Gravity.CENTER_VERTICAL);
    top.setMinimumHeight(Views.dp(a, 52));
    View mark;
    if (r == null) {
      ProgressBar spin = new ProgressBar(a);
      spin.setIndeterminateTintList(ColorStateList.valueOf(a.getColor(color.op_text_muted)));
      mark = spin;
    } else {
      int glyph, tint;
      switch (r.state) {
        case MET:
          glyph = dev.mokomis.oppopilot.core.R.drawable.op_ic_check_circle;
          tint = color.op_success;
          break;
        case MISSING:
          glyph = dev.mokomis.oppopilot.core.R.drawable.op_ic_cancel;
          tint = req.required ? color.op_danger : color.op_warning;
          break;
        default:
          glyph = dev.mokomis.oppopilot.core.R.drawable.op_ic_help_outline;
          tint = color.op_text_muted;
      }
      mark = Views.icon(a, glyph, a.getColor(tint), 26);
    }
    LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(Views.dp(a, 26), Views.dp(a, 26));
    mp.setMargins(0, 0, Views.dp(a, 14), 0);
    top.addView(mark, mp);
    LinearLayout words = new LinearLayout(a);
    words.setOrientation(LinearLayout.VERTICAL);
    TextView title = new TextView(a);
    title.setText(req.title);
    title.setTextSize(Views.BODY + 1);
    title.setTypeface(Views.medium());
    title.setTextColor(a.getColor(color.op_text));
    words.addView(title);
    TextView detail = new TextView(a);
    detail.setText(r == null ? "Checking…" : r.detail);
    detail.setTextSize(Views.CAPTION + 1);
    detail.setTextColor(a.getColor(color.op_text_secondary));
    detail.setLineSpacing(0, 1.15f);
    words.addView(detail);
    top.addView(words, new LinearLayout.LayoutParams(0, -2, 1));
    String state =
        r == null
            ? "checking"
            : r.state == State.MET ? "ready" : r.state == State.MISSING ? "not ready" : "unknown";
    top.setContentDescription(req.title + ": " + state + ". " + (r == null ? "" : r.detail));
    row.addView(top);

    if (r == null || r.state == State.MET) {
      row.setPadding(0, Views.dp(a, 6), 0, Views.dp(a, 6));
      return;
    }
    LinearLayout help = new LinearLayout(a);
    help.setOrientation(LinearLayout.VERTICAL);
    help.setPadding(Views.dp(a, 40), 0, 0, Views.dp(a, 8));
    Views.caption(help, req.why);
    String[] steps = req.howTo.split("\n");
    StringBuilder how = new StringBuilder();
    for (int i = 0; i < steps.length; i++)
      how.append(i == 0 ? "" : "\n")
          .append(steps.length > 1 ? (i + 1) + ".  " : "")
          .append(steps[i]);
    TextView howText = Views.body(help, how.toString());
    howText.setTextColor(a.getColor(color.op_text));
    LinearLayout actions = Views.actions(help);
    if (req.action != null)
      Views.primaryButton(actions, req.actionLabel, () -> runAction(req));
    if (req.link != null)
      Views.button(actions, req.linkLabel + " ↗", () -> Views.openLink(a, req.link));
    if (req.openPackage != null
        && a.getPackageManager().getLaunchIntentForPackage(req.openPackage) != null)
      Views.button(
          actions,
          "Open KernelSU",
          () -> a.startActivity(a.getPackageManager().getLaunchIntentForPackage(req.openPackage)));
    if (actions.getChildCount() == 0) help.removeView(actions);
    row.addView(help);
    row.setPadding(0, Views.dp(a, 6), 0, Views.dp(a, 6));
  }

  private void runAction(Requirement req) {
    worker.execute(
        () -> {
          try {
            req.action.run(a, root);
          } catch (Exception e) {
            String why = e.getMessage() == null ? e.toString() : e.getMessage();
            a.runOnUiThread(
                () -> Toast.makeText(a, req.actionLabel + " failed: " + why, Toast.LENGTH_LONG).show());
          }
        });
  }

  /** The user left Ember, likely to follow a step in another app. */
  void left() {
    away = true;
  }

  /** Back in Ember: check again so steps done elsewhere show up without tapping Check again. */
  void returned() {
    if (!away) return;
    away = false;
    check();
  }

  private void proceed() {
    if (running) return;
    int missing = missingRequired();
    if (missing == 0) {
      markDone(a);
      proceed.run();
      return;
    }
    new AlertDialog.Builder(a)
        .setTitle(missing == 1 ? "1 required item isn't ready" : missing + " required items aren't ready")
        .setMessage(
            "You can look around, but Ember's fixes won't work until every required item has a"
                + " tick. You can run this checklist again from Recovery.")
        .setNegativeButton("Stay here", null)
        .setPositiveButton(
            "Proceed anyway",
            (d, w) -> {
              markDone(a);
              proceed.run();
            })
        .show();
  }
}
