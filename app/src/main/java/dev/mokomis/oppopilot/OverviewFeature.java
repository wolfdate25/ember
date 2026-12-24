// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.view.*;
import android.widget.*;
import dev.mokomis.oppopilot.core.*;
import dev.mokomis.oppopilot.core.R.color;
import java.util.*;

/** Feature-owned controls are composed here; device commands stay in feature modules. */
final class OverviewFeature implements Feature {
  public String id() {
    return "overview";
  }

  public String title() {
    return "Dashboard";
  }

  public String description() {
    return "Every fix and whether it is active right now.";
  }

  public int icon() {
    return R.drawable.op_ic_feature_overview;
  }

  public View createPage(Context c, FeatureHost h) {
    return new Page(c, h).view();
  }

  /** One feature's controls, or a marker that its state could not be read. */
  private static final class Section {
    final Feature feature;
    final List<DashboardControl> controls;
    final boolean failed;

    Section(Feature feature, List<DashboardControl> controls, boolean failed) {
      this.feature = feature;
      this.controls = controls;
      this.failed = failed;
    }
  }

  private static final class Page {
    final Context c;
    final FeatureHost h;
    final LinearLayout root, banner, summary, sections;
    final Switch activeOnly;
    List<Section> lastFound = Collections.emptyList();

    Page(Context c, FeatureHost h) {
      this.c = c;
      this.h = h;
      root = Views.page(c);
      Views.header(
          root,
          "Dashboard",
          "What each fix is doing on this tablet right now. Nothing changes until you confirm.",
          () -> refresh(true));
      banner = new LinearLayout(c);
      banner.setOrientation(LinearLayout.VERTICAL);
      root.addView(banner, new LinearLayout.LayoutParams(-1, -2));
      summary = new LinearLayout(c);
      root.addView(summary, new LinearLayout.LayoutParams(-1, -2));

      LinearLayout filterRow = new LinearLayout(c);
      filterRow.setGravity(Gravity.CENTER_VERTICAL);
      filterRow.setPadding(Views.dp(c, 4), 0, Views.dp(c, 4), Views.dp(c, 12));
      TextView filterHint = Views.caption(filterRow, "Filter controls");
      filterHint.setLayoutParams(new LinearLayout.LayoutParams(0, -2, 1));
      activeOnly = new Switch(c);
      activeOnly.setText("Active only");
      activeOnly.setTextSize(Views.CAPTION + 1);
      activeOnly.setTextColor(c.getColor(color.op_text_secondary));
      activeOnly.setSwitchPadding(Views.dp(c, 8));
      activeOnly.setMinHeight(Views.dp(c, 48));
      Views.tint(activeOnly);
      activeOnly.setOnCheckedChangeListener((b, on) -> renderSections());
      filterRow.addView(activeOnly);
      root.addView(filterRow, new LinearLayout.LayoutParams(-1, -2));

      sections = new LinearLayout(c);
      sections.setOrientation(LinearLayout.VERTICAL);
      Views.caption(sections, "Reading device status…");
      root.addView(sections);
    }

    View view() {
      View view = Views.scroll(root);
      refresh(false);
      checkForUpdateInBackground();
      return view;
    }

    void refresh(boolean manual) {
      if (manual) VectorCli.invalidate(h.root());
      h.load("Reading device status", this::read, this::render);
    }

    /**
     * Refreshes the update cache off the blocking dashboard task, then redraws just the banner. The
     * network call (throttled to once a day) must never sit inside "Reading device status".
     */
    void checkForUpdateInBackground() {
      Thread t =
          new Thread(
              () -> {
                dev.mokomis.oppopilot.updates.AppUpdater.maybeRefresh(c);
                banner.post(this::renderUpdateBanner);
              });
      t.setDaemon(true);
      t.start();
    }

    List<Section> read() {
      try {
        VectorCli.prefetch(h.root());
      } catch (Exception ignored) {
      }
      List<Section> found = new ArrayList<>();
      for (Feature feature : FeatureRegistry.all()) {
        try {
          List<DashboardControl> controls = feature.dashboard(c, h);
          if (!controls.isEmpty()) found.add(new Section(feature, controls, false));
        } catch (Exception e) {
          found.add(
              new Section(
                  feature,
                  Collections.singletonList(
                      new DashboardControl(
                          feature.title(),
                          "Its status couldn't be read. Open the page to check root access and"
                              + " compatibility.",
                          "Status unavailable",
                          null,
                          feature.id(),
                          "",
                          "",
                          null)),
                  true));
        }
      }
      return found;
    }

    void render(List<Section> found) {
      lastFound = found;
      int active = 0, off = 0, unknown = 0;
      for (Section s : found)
        for (DashboardControl d : s.controls) {
          if (d.enabled == null) {
            if (d.change != null || s.failed) unknown++;
          } else if (d.enabled) active++;
          else off++;
        }
      summary.removeAllViews();
      summary.setOrientation(LinearLayout.HORIZONTAL);
      stat(String.valueOf(active), "Active", color.op_success);
      stat(String.valueOf(off), "Off", color.op_danger);
      stat(String.valueOf(unknown), "Unknown", color.op_text_secondary);
      renderSections();
      renderUpdateBanner();
    }

    void renderSections() {
      sections.removeAllViews();
      boolean onlyOn = activeOnly.isChecked();
      int shownSections = 0;
      for (Section s : lastFound) {
        if (!onlyOn) {
          section(s);
          shownSections++;
        } else {
          List<DashboardControl> activeControls = new ArrayList<>();
          for (DashboardControl d : s.controls) {
            if (Boolean.TRUE.equals(d.enabled)) activeControls.add(d);
          }
          if (!activeControls.isEmpty()) {
            section(new Section(s.feature, activeControls, s.failed));
            shownSections++;
          }
        }
      }
      if (onlyOn && shownSections == 0) {
        Views.caption(sections, "No active fixes right now. Turn off Active only to see all controls.");
      }
    }

    /** Dismissible "update available" notice at the top of the dashboard. */
    void renderUpdateBanner() {
      banner.removeAllViews();
      dev.mokomis.oppopilot.core.AppUpdate.Release r =
          dev.mokomis.oppopilot.updates.AppUpdater.availableUpdate(c);
      if (r == null) return;
      Views.callout(
          banner,
          Views.Tone.INFO,
          "Update available: Ember " + r.versionName,
          "A newer Ember release is on GitHub. Updating installs it in place, verified against"
              + " its checksum and signing key.");
      LinearLayout actions = Views.actions(banner);
      Views.primaryButton(
          actions,
          "Update…",
          () ->
              h.confirm(
                  "Install Ember " + r.versionName + "?",
                  "Ember downloads this release from GitHub, checks its checksum and that it's signed"
                      + " with the same key as your copy, then installs it over the current version."
                      + " Ember briefly closes. Your settings and root helpers are kept.",
                  "Install",
                  () ->
                      h.task(
                          "Downloading and installing " + r.versionName,
                          () -> dev.mokomis.oppopilot.updates.AppUpdater.downloadAndInstall(c, h.root(), r),
                          h::message)));
      Views.button(
          actions,
          "Dismiss",
          () -> {
            dev.mokomis.oppopilot.updates.AppUpdater.dismiss(c, r.versionName);
            banner.removeAllViews();
          });
    }

    void stat(String value, String label, int tone) {
      LinearLayout box = new LinearLayout(c);
      box.setOrientation(LinearLayout.VERTICAL);
      GradientDrawable bg = Views.rounded(c, c.getColor(color.op_surface), 16);
      bg.setStroke(Views.dp(c, 1), c.getColor(color.op_outline));
      box.setBackground(bg);
      box.setPadding(Views.dp(c, 16), Views.dp(c, 12), Views.dp(c, 16), Views.dp(c, 12));
      TextView number = new TextView(c);
      number.setText(value);
      number.setTextSize(Views.DISPLAY);
      number.setTypeface(Views.medium());
      number.setTextColor(c.getColor(tone));
      box.addView(number);
      TextView name = new TextView(c);
      name.setText(label);
      name.setTextSize(Views.CAPTION);
      name.setTextColor(c.getColor(color.op_text_secondary));
      box.addView(name);
      box.setContentDescription(value + " " + label);
      LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -2, 1);
      p.setMargins(0, 0, summary.getChildCount() < 2 ? Views.dp(c, 12) : 0, Views.dp(c, 24));
      summary.addView(box, p);
    }

    void section(Section s) {
      LinearLayout head = new LinearLayout(c);
      head.setGravity(Gravity.CENTER_VERTICAL);
      if (s.feature.icon() != 0) {
        ImageView i = Views.icon(c, s.feature.icon(), c.getColor(color.op_primary), 20);
        ((LinearLayout.LayoutParams) i.getLayoutParams()).setMargins(0, 0, Views.dp(c, 10), 0);
        head.addView(i);
      }
      TextView name = new TextView(c);
      name.setText(s.feature.title());
      name.setTextSize(Views.TITLE);
      name.setTypeface(Views.medium());
      name.setTextColor(c.getColor(color.op_text));
      head.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
      TextView open = new TextView(c);
      open.setText("Open page");
      open.setTextSize(Views.CAPTION + 1);
      open.setTypeface(Views.medium());
      open.setTextColor(c.getColor(color.op_primary));
      open.setGravity(Gravity.CENTER);
      open.setMinHeight(Views.dp(c, 48));
      open.setPadding(Views.dp(c, 12), 0, Views.dp(c, 4), 0);
      open.setCompoundDrawablesRelativeWithIntrinsicBounds(
          0, 0, dev.mokomis.oppopilot.core.R.drawable.op_ic_chevron_right, 0);
      open.setCompoundDrawableTintList(ColorStateList.valueOf(c.getColor(color.op_primary)));
      open.setContentDescription("Open " + s.feature.title());
      open.setOnClickListener(v -> h.openFeature(s.feature.id()));
      head.addView(open);
      LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(-1, -2);
      hp.setMargins(0, 0, 0, Views.dp(c, 8));
      sections.addView(head, hp);

      int width = c.getResources().getConfiguration().screenWidthDp - (Views.wide(c) ? 100 : 0);
      int columns = width >= 1000 ? 3 : width >= 560 ? 2 : 1;
      LinearLayout row = null;
      for (int i = 0; i < s.controls.size(); i++) {
        if (i % columns == 0) {
          row = new LinearLayout(c);
          LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(-1, -2);
          rp.setMargins(0, 0, 0, Views.dp(c, 12));
          sections.addView(row, rp);
        }
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, -1, 1);
        if (i % columns != columns - 1) p.setMargins(0, 0, Views.dp(c, 12), 0);
        row.addView(card(s.controls.get(i), s.failed), p);
      }
      for (int i = s.controls.size() % columns; i > 0 && i < columns; i++) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, 1, 1);
        if (i != columns - 1) p.setMargins(0, 0, Views.dp(c, 12), 0);
        row.addView(new View(c), p);
      }
      View gap = new View(c);
      sections.addView(gap, new LinearLayout.LayoutParams(-1, Views.dp(c, 16)));
    }

    View card(DashboardControl item, boolean failed) {
      LinearLayout card = new LinearLayout(c);
      card.setOrientation(LinearLayout.VERTICAL);
      GradientDrawable bg = Views.rounded(c, c.getColor(color.op_surface), 20);
      bg.setStroke(Views.dp(c, 1), c.getColor(color.op_outline));
      card.setBackground(bg);
      card.setPadding(Views.dp(c, 18), Views.dp(c, 16), Views.dp(c, 14), Views.dp(c, 10));

      LinearLayout top = new LinearLayout(c);
      top.setGravity(Gravity.TOP);
      TextView title = new TextView(c);
      title.setText(item.title);
      title.setTextSize(Views.HEADING);
      title.setTypeface(Views.medium());
      title.setTextColor(c.getColor(color.op_text));
      LinearLayout.LayoutParams tp = new LinearLayout.LayoutParams(0, -2, 1);
      tp.setMargins(0, 0, Views.dp(c, 10), 0);
      top.addView(title, tp);
      boolean perApp = item.enabled == null && item.change == null && !failed;
      top.addView(
          Views.pill(
              c,
              item.enabled,
              item.enabled != null ? (item.enabled ? "ON" : "OFF") : perApp ? "PER APP" : "UNKNOWN"));
      card.addView(top);

      if (item.fix != null) {
        TextView fixes = new TextView(c);
        fixes.setText("Fixes: " + item.fix.summary);
        fixes.setTextSize(Views.CAPTION + 1);
        fixes.setTextColor(c.getColor(color.op_text_secondary));
        fixes.setLineSpacing(0, 1.18f);
        fixes.setPadding(0, Views.dp(c, 8), 0, 0);
        card.addView(fixes);
      }
      TextView detail = new TextView(c);
      detail.setText(item.detail + (item.status.isEmpty() ? "" : "\n" + item.status));
      detail.setTextSize(Views.CAPTION);
      detail.setTextColor(c.getColor(color.op_text_muted));
      detail.setLineSpacing(0, 1.18f);
      detail.setPadding(0, Views.dp(c, 8), 0, 0);
      card.addView(detail, new LinearLayout.LayoutParams(-1, 0, 1));

      LinearLayout footer = new LinearLayout(c);
      footer.setGravity(Gravity.CENTER_VERTICAL);
      footer.setPadding(0, Views.dp(c, 6), 0, 0);
      TextView details = new TextView(c);
      details.setText(item.destination.equals("apps") ? "Choose apps" : "Details");
      details.setTextSize(Views.CAPTION + 1);
      details.setTypeface(Views.medium());
      details.setTextColor(c.getColor(color.op_primary));
      details.setMinHeight(Views.dp(c, 48));
      details.setGravity(Gravity.CENTER_VERTICAL);
      details.setPadding(0, 0, Views.dp(c, 16), 0);
      details.setContentDescription(
          (item.destination.equals("apps") ? "Choose apps for " : "Details for ") + item.title);
      details.setOnClickListener(v -> h.openFeature(item.destination));
      footer.addView(details);
      footer.addView(new View(c), new LinearLayout.LayoutParams(0, 1, 1));
      if (item.enabled != null && item.change != null) {
        Switch toggle = new Switch(c);
        toggle.setChecked(item.enabled);
        toggle.setMinHeight(Views.dp(c, 48));
        Views.tint(toggle);
        toggle.setContentDescription(item.title + ": " + (item.enabled ? "on" : "off"));
        toggle.setOnClickListener(
            v -> {
              toggle.setChecked(item.enabled);
              boolean target = !item.enabled;
              h.confirm(
                  (target ? "Turn on " : "Turn off ") + item.title + "?",
                  target ? item.onMessage : item.offMessage,
                  target ? "Turn on" : "Turn off",
                  () ->
                      h.task(
                          (target ? "Turning on " : "Turning off ") + item.title,
                          () -> {
                            item.change.set(target);
                            return read();
                          },
                          this::render));
            });
        footer.addView(toggle);
      }
      card.addView(footer);
      return card;
    }
  }
}
