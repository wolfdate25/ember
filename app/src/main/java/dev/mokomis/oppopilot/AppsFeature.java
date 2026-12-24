// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot;

import android.app.AlertDialog;
import android.content.*;
import android.content.pm.*;
import android.content.res.ColorStateList;
import android.graphics.drawable.Drawable;
import android.text.*;
import android.view.*;
import android.widget.*;
import dev.mokomis.oppopilot.audio.AudioFeature;
import dev.mokomis.oppopilot.audio.AudioRepository;
import dev.mokomis.oppopilot.core.*;
import dev.mokomis.oppopilot.core.R.color;
import dev.mokomis.oppopilot.display.*;
import dev.mokomis.oppopilot.stylus.*;
import java.util.*;

/** One catalogue serves all per-package controls; no second app scanner per feature. */
final class AppsFeature implements Feature {
  public String id() {
    return "apps";
  }

  public String title() {
    return "Apps";
  }

  public String description() {
    return "Refresh rate, low-latency stylus and low-latency audio for each app.";
  }

  public int icon() {
    return R.drawable.op_ic_feature_apps;
  }

  public View createPage(Context c, FeatureHost host) {
    FrameLayout frame = new FrameLayout(c);
    frame.addView(
        new Page(c, host).view, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER_HORIZONTAL));
    return frame;
  }

  private static final class AppEntry {
    final String label, pkg;
    final Drawable icon;
    int audio = -1, stylus = -1, mode;

    AppEntry(String label, String pkg, Drawable icon) {
      this.label = label;
      this.pkg = pkg;
      this.icon = icon;
    }

    boolean customized() {
      return mode != 0 || audio > 0 || stylus > 0;
    }
  }

  private static final String[] RATE_LABELS = {"Adaptive", "60 Hz", "120 Hz", "144 Hz"};
  private static final String[] RATE_CHOICES = {
    "Adaptive — ColorOS decides (default)",
    "60 Hz — lowest power",
    "120 Hz",
    "144 Hz — smoothest, most power"
  };
  private static final int[] RATE_MODES = {0, 2, 3, 4};

  private enum AppFilter {
    ALL("All"),
    CUSTOMIZED("Customized"),
    REFRESH("Refresh"),
    STYLUS("Stylus"),
    AUDIO("Audio");

    final String label;

    AppFilter(String label) {
      this.label = label;
    }

    boolean matches(AppEntry a) {
      switch (this) {
        case CUSTOMIZED:
          return a.customized();
        case REFRESH:
          return a.mode != 0;
        case STYLUS:
          return a.stylus > 0;
        case AUDIO:
          return a.audio > 0;
        default:
          return true;
      }
    }
  }

  private static final class Page {
    final Context context;
    final FeatureHost host;
    final AudioRepository audio;
    final DisplayRepository display;
    final StylusRepository stylus;
    final LinearLayout view;
    final TextView status;
    final EditText search;
    final Map<AppFilter, TextView> filterChips = new EnumMap<>(AppFilter.class);
    final AppAdapter adapter = new AppAdapter();
    final List<AppEntry> apps = new ArrayList<>(), shown = new ArrayList<>();
    AppFilter activeFilter = AppFilter.ALL;
    boolean stylusUnavailable;

    Page(Context c, FeatureHost h) {
      context = c;
      host = h;
      audio = new AudioRepository(h.root());
      display = new DisplayRepository(h.root());
      stylus = new StylusRepository(h.root());
      view = Views.page(c);
      view.setPadding(view.getPaddingLeft(), view.getPaddingTop(), view.getPaddingRight(), 0);
      Views.header(
          view,
          "Apps",
          "Choose refresh rate, low-latency stylus and low-latency audio for each app. Only the"
              + " apps you change are affected.",
          this::load);

      search = new EditText(c);
      search.setHint("Search apps (name, package, 초성)");
      search.setSingleLine(true);
      search.setTextSize(Views.BODY);
      search.setTextColor(c.getColor(color.op_text));
      search.setHintTextColor(c.getColor(color.op_text_muted));
      search.setBackground(Views.rounded(c, c.getColor(color.op_surface_high), 24));
      search.setPadding(Views.dp(c, 18), 0, Views.dp(c, 18), 0);
      search.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH);
      view.addView(search, new LinearLayout.LayoutParams(-1, Views.dp(c, 48)));

      HorizontalScrollView chipScroll = new HorizontalScrollView(c);
      chipScroll.setHorizontalScrollBarEnabled(false);
      LinearLayout chips = new LinearLayout(c);
      chips.setPadding(0, Views.dp(c, 10), 0, Views.dp(c, 2));
      for (AppFilter f : AppFilter.values()) {
        TextView chip = new TextView(c);
        chip.setText(f.label);
        chip.setTextSize(Views.CAPTION + 1);
        chip.setTypeface(Views.medium());
        chip.setGravity(Gravity.CENTER);
        chip.setPadding(Views.dp(c, 14), Views.dp(c, 7), Views.dp(c, 14), Views.dp(c, 7));
        chip.setMinHeight(Views.dp(c, 36));
        chip.setOnClickListener(
            v -> {
              if (activeFilter != f) {
                activeFilter = f;
                updateFilterChips();
                filter();
              }
            });
        LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(-2, -2);
        cp.setMargins(0, 0, Views.dp(c, 8), 0);
        chips.addView(chip, cp);
        filterChips.put(f, chip);
      }
      chipScroll.addView(chips);
      view.addView(chipScroll, new LinearLayout.LayoutParams(-1, -2));
      updateFilterChips();

      status = Views.caption(view, "Loading installed apps…");
      status.setPadding(Views.dp(c, 4), Views.dp(c, 10), 0, Views.dp(c, 6));

      ListView list = new ListView(c);
      list.addHeaderView(help(), null, false);
      if (Views.wide(c)) list.addHeaderView(columns(), null, false);
      list.setAdapter(adapter);
      list.setDivider(new android.graphics.drawable.ColorDrawable(c.getColor(color.op_outline)));
      list.setDividerHeight(Math.max(1, Views.dp(c, 1)));
      list.setSelector(new android.graphics.drawable.ColorDrawable(0));
      list.setClipToPadding(false);
      list.setPadding(0, 0, 0, Views.dp(c, 24));
      view.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
      search.addTextChangedListener(
          new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int st, int n, int a) {}

            public void onTextChanged(CharSequence s, int st, int b, int count) {
              filter();
            }

            public void afterTextChanged(Editable e) {}
          });
      load();
    }

    /** Collapsed explanation of both per-app fixes, shown above the list. */
    View help() {
      LinearLayout holder = new LinearLayout(context);
      holder.setOrientation(LinearLayout.VERTICAL);
      holder.setPadding(0, Views.dp(context, 6), 0, 0);
      LinearLayout card = Views.card(holder);
      card.setPadding(Views.dp(context, 18), Views.dp(context, 6), Views.dp(context, 18), 6);
      LinearLayout more =
          Views.disclosure(card, "What these settings fix", "apps.help", false);
      for (Fix fix :
          new Fix[] {DisplayFeature.REFRESH, StylusFeature.STYLUS_APPS, AudioFeature.LOW_LATENCY}) {
        Views.heading(more, fix.name);
        Views.body(more, fix.summary + " " + fix.solution);
        Views.caption(more, fix.caveats);
        View gap = new View(context);
        more.addView(gap, new LinearLayout.LayoutParams(-1, Views.dp(context, 10)));
      }
      return holder;
    }

    View columns() {
      LinearLayout row = new LinearLayout(context);
      row.setGravity(Gravity.CENTER_VERTICAL);
      row.setPadding(Views.dp(context, 12), Views.dp(context, 4), Views.dp(context, 12), 8);
      row.addView(columnLabel("App"), new LinearLayout.LayoutParams(0, -2, 1));
      row.addView(
          columnLabel("Refresh"), new LinearLayout.LayoutParams(Views.dp(context, 104), -2));
      TextView st = columnLabel("Stylus");
      st.setGravity(Gravity.END);
      LinearLayout.LayoutParams sp = new LinearLayout.LayoutParams(Views.dp(context, 76), -2);
      sp.setMargins(Views.dp(context, 6), 0, 0, 0);
      row.addView(st, sp);
      TextView a = columnLabel("Audio");
      a.setGravity(Gravity.END);
      LinearLayout.LayoutParams ap = new LinearLayout.LayoutParams(Views.dp(context, 84), -2);
      ap.setMargins(Views.dp(context, 6), 0, 0, 0);
      row.addView(a, ap);
      return row;
    }

    TextView columnLabel(String text) {
      TextView t = new TextView(context);
      t.setText(text.toUpperCase(Locale.ROOT));
      t.setTextSize(12);
      t.setLetterSpacing(0.06f);
      t.setTypeface(Views.medium());
      t.setTextColor(context.getColor(color.op_text_muted));
      return t;
    }

    void load() {
      host.load(
          "Loading apps and their rules",
          () -> {
            PackageManager pm = context.getPackageManager();
            List<ResolveInfo> launch =
                pm.queryIntentActivities(
                    new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0);
            Set<String> seen = new HashSet<>();
            List<AppEntry> found = new ArrayList<>();
            for (ResolveInfo info : launch)
              if (seen.add(info.activityInfo.packageName))
                found.add(
                    new AppEntry(
                        info.loadLabel(pm).toString(),
                        info.activityInfo.packageName,
                        info.loadIcon(pm)));
            found.sort(Comparator.comparing(a -> a.label.toLowerCase(Locale.ROOT)));
            audio.load();
            boolean stylusFailed = false;
            try {
              stylus.load();
            } catch (Throwable ignored) {
              stylusFailed = true;
            }
            stylusUnavailable = stylusFailed;
            Map<String, Integer> modes = display.read();
            for (AppEntry entry : found) {
              entry.audio = audio.eligibility(entry.pkg);
              entry.stylus = stylus.status(entry.pkg);
              entry.mode = modes.getOrDefault(RefreshRuleKey.propertyFor(entry.pkg), 0);
            }
            return found;
          },
          found -> {
            apps.clear();
            apps.addAll(found);
            filter();
          });
    }

    void updateFilterChips() {
      for (Map.Entry<AppFilter, TextView> e : filterChips.entrySet()) {
        boolean on = e.getKey() == activeFilter;
        TextView chip = e.getValue();
        chip.setBackground(
            Views.rounded(
                context,
                context.getColor(on ? color.op_primary_container : color.op_surface_high),
                18));
        chip.setTextColor(
            context.getColor(on ? color.op_on_primary_container : color.op_text_secondary));
        chip.setSelected(on);
      }
    }

    void filter() {
      String q = search.getText().toString().trim();
      shown.clear();
      int customized = 0;
      List<Map.Entry<AppEntry, Integer>> scored = new ArrayList<>();
      for (AppEntry a : apps) {
        if (a.customized()) customized++;
        if (!activeFilter.matches(a)) continue;
        if (q.isEmpty()) {
          shown.add(a);
        } else {
          int s = KoreanMatcher.score(q, a.label, a.pkg);
          if (s > 0) scored.add(new AbstractMap.SimpleEntry<>(a, s));
        }
      }
      if (!q.isEmpty()) {
        scored.sort(
            (x, y) -> {
              int cmp = Integer.compare(y.getValue(), x.getValue());
              return cmp != 0
                  ? cmp
                  : x.getKey().label.compareToIgnoreCase(y.getKey().label);
            });
        for (Map.Entry<AppEntry, Integer> e : scored) shown.add(e.getKey());
      }
      status.setText(
          apps.size()
              + " apps · "
              + customized
              + " customized"
              + (shown.size() != apps.size() ? " · " + shown.size() + " shown" : "")
              + (stylusUnavailable ? " · stylus config unavailable" : ""));
      adapter.notifyDataSetChanged();
    }

    void refreshDialog(AppEntry app) {
      int checked = 0;
      for (int i = 0; i < RATE_MODES.length; i++) if (RATE_MODES[i] == app.mode) checked = i;
      int[] choice = {checked};
      new AlertDialog.Builder(context)
          .setTitle("Refresh rate for " + app.label)
          .setSingleChoiceItems(RATE_CHOICES, checked, (dialog, which) -> choice[0] = which)
          .setNegativeButton("Cancel", null)
          .setPositiveButton(
              "Save",
              (dialog, which) -> {
                int mode = RATE_MODES[choice[0]];
                if (mode == app.mode) return;
                host.task(
                    "Saving refresh rate for " + app.label,
                    () -> {
                      List<String> packages = new ArrayList<>();
                      for (AppEntry entry : apps) packages.add(entry.pkg);
                      display.set(app.pkg, mode, packages);
                      return mode;
                    },
                    saved -> {
                      app.mode = saved;
                      filter();
                      host.message(
                          app.label
                              + ": "
                              + rate(saved)
                              + ". Takes effect while Ember's display hook is active.");
                    });
              })
          .show();
    }

    void setStylus(AppEntry app, boolean enabled) {
      boolean alsoLock120 = enabled && app.mode == 0;
      host.confirm(
          (enabled ? "Enable" : "Disable") + " low-latency stylus for " + app.label + "?",
          (enabled
                  ? "Applies stock Notes touch-IC sensitivity (pen_sensitive_level=3,"
                      + " set_package_type=40960) and VRR VSync phase offset (-2.0 / +2.0)."
                      + (alsoLock120
                          ? "\n\nAlso sets refresh rate to 120 Hz (currently Adaptive)."
                          : "")
                      + "\n\nReloads com.oplus.gesture immediately; no reboot required for touch"
                      + " sensitivity."
                  : "Removes this app from Ember's stylus touch-IC block and VRR VSync offset"
                      + " whitelist. Any manual refresh rate rule is kept."),
          enabled ? "Enable" : "Disable",
          () ->
              host.task(
                  "Saving stylus setting for " + app.label,
                  () -> {
                    List<String> packages = new ArrayList<>();
                    for (AppEntry entry : apps) packages.add(entry.pkg);
                    stylus.setPackage(app.pkg, enabled, packages);
                    int nextMode = app.mode;
                    if (alsoLock120) {
                      display.set(app.pkg, 3, packages);
                      nextMode = 3;
                    }
                    return new int[] {stylus.status(app.pkg), nextMode};
                  },
                  saved -> {
                    app.stylus = saved[0];
                    app.mode = saved[1];
                    filter();
                    host.message(
                        app.label
                            + ": stylus "
                            + (enabled ? "enabled" : "disabled")
                            + ". Re-enter the app to apply.");
                  }));
    }

    void setAudio(AppEntry app, boolean enabled) {
      host.confirm(
          (enabled ? "Allow" : "Stop allowing") + " low-latency audio for " + app.label + "?",
          (enabled
                  ? "Adds this app to both ColorOS low-latency audio allowlists. "
                  : "Removes this app from both ColorOS low-latency audio allowlists. ")
              + "Other apps stay as they are.\n\nSound stops for a moment while audio restarts."
              + " The MMAP part takes effect after the next reboot.",
          enabled ? "Allow" : "Stop allowing",
          () ->
              host.task(
                  "Saving audio setting for " + app.label,
                  () -> {
                    audio.set(app.pkg, enabled);
                    return audio.eligibility(app.pkg);
                  },
                  saved -> {
                    app.audio = saved;
                    filter();
                    host.message("Saved. The MMAP part takes effect after the next reboot.");
                  }));
    }

    private static final class RowHolder {
      final boolean wide;
      final ImageView icon;
      final TextView name, pkg, rate, stylusState, audioState;
      final Switch stylusToggle, audioToggle;

      RowHolder(
          boolean wide,
          ImageView icon,
          TextView name,
          TextView pkg,
          TextView rate,
          Switch stylusToggle,
          TextView stylusState,
          Switch audioToggle,
          TextView audioState) {
        this.wide = wide;
        this.icon = icon;
        this.name = name;
        this.pkg = pkg;
        this.rate = rate;
        this.stylusToggle = stylusToggle;
        this.stylusState = stylusState;
        this.audioToggle = audioToggle;
        this.audioState = audioState;
      }
    }

    final class AppAdapter extends BaseAdapter {
      public int getCount() {
        return shown.size();
      }

      public Object getItem(int n) {
        return shown.get(n);
      }

      public long getItemId(int n) {
        return n;
      }

      public View getView(int n, View old, ViewGroup parent) {
        Context c = context;
        AppEntry app = shown.get(n);
        boolean wide = Views.wide(c);
        LinearLayout row;
        RowHolder h;
        if (old instanceof LinearLayout
            && old.getTag() instanceof RowHolder
            && ((RowHolder) old.getTag()).wide == wide) {
          row = (LinearLayout) old;
          h = (RowHolder) old.getTag();
        } else {
          row = new LinearLayout(c);
          row.setGravity(Gravity.CENTER_VERTICAL);
          row.setPadding(Views.dp(c, 12), Views.dp(c, 10), Views.dp(c, 12), Views.dp(c, 10));
          ImageView icon = new ImageView(c);
          icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
          row.addView(icon, new LinearLayout.LayoutParams(Views.dp(c, 40), Views.dp(c, 40)));
          LinearLayout label = new LinearLayout(c);
          label.setOrientation(LinearLayout.VERTICAL);
          label.setPadding(Views.dp(c, 10), 0, Views.dp(c, 6), 0);
          TextView name = new TextView(c);
          name.setTextSize(Views.BODY + 1);
          name.setTypeface(Views.medium());
          name.setTextColor(c.getColor(color.op_text));
          name.setSingleLine(true);
          name.setEllipsize(TextUtils.TruncateAt.END);
          label.addView(name);
          TextView pkg = new TextView(c);
          pkg.setTextSize(12);
          pkg.setTextColor(c.getColor(color.op_text_muted));
          pkg.setSingleLine(true);
          pkg.setEllipsize(TextUtils.TruncateAt.MIDDLE);
          label.addView(pkg);
          row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));

          TextView rate = new TextView(c);
          rate.setTextSize(Views.CAPTION + 1);
          rate.setTypeface(Views.medium());
          rate.setGravity(Gravity.CENTER_VERTICAL);
          rate.setPadding(Views.dp(c, 10), 0, Views.dp(c, 6), 0);
          rate.setCompoundDrawablesRelativeWithIntrinsicBounds(
              0, 0, dev.mokomis.oppopilot.core.R.drawable.op_ic_expand_more, 0);
          row.addView(rate, new LinearLayout.LayoutParams(Views.dp(c, 104), Views.dp(c, 40)));

          LinearLayout stylusBox = new LinearLayout(c);
          stylusBox.setOrientation(LinearLayout.VERTICAL);
          stylusBox.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
          Switch stylusToggle = new Switch(c);
          Views.tint(stylusToggle);
          stylusBox.addView(stylusToggle);
          TextView stylusState = new TextView(c);
          stylusState.setTextSize(12);
          stylusState.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
          stylusBox.addView(stylusState);
          LinearLayout.LayoutParams sp =
              new LinearLayout.LayoutParams(wide ? Views.dp(c, 76) : -2, -2);
          sp.setMargins(Views.dp(c, 6), 0, 0, 0);
          row.addView(stylusBox, sp);

          LinearLayout audioBox = new LinearLayout(c);
          audioBox.setOrientation(LinearLayout.VERTICAL);
          audioBox.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
          Switch toggle = new Switch(c);
          Views.tint(toggle);
          audioBox.addView(toggle);
          TextView state = new TextView(c);
          state.setTextSize(12);
          state.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
          audioBox.addView(state);
          LinearLayout.LayoutParams ap =
              new LinearLayout.LayoutParams(wide ? Views.dp(c, 84) : -2, -2);
          ap.setMargins(Views.dp(c, 6), 0, 0, 0);
          row.addView(audioBox, ap);

          h = new RowHolder(wide, icon, name, pkg, rate, stylusToggle, stylusState, toggle, state);
          row.setTag(h);
        }

        h.icon.setImageDrawable(app.icon);
        h.name.setText(app.label);
        h.pkg.setText(app.pkg);

        boolean custom = app.mode != 0;
        int rateTextColor =
            c.getColor(custom ? color.op_on_primary_container : color.op_text_secondary);
        h.rate.setText(rate(app.mode));
        h.rate.setTextColor(rateTextColor);
        h.rate.setBackground(
            Views.rounded(
                c, c.getColor(custom ? color.op_primary_container : color.op_surface_high), 12));
        h.rate.setCompoundDrawableTintList(ColorStateList.valueOf(rateTextColor));
        h.rate.setContentDescription(app.label + " refresh rate: " + rate(app.mode) + ". Change");
        h.rate.setOnClickListener(v -> refreshDialog(app));

        boolean stylusEnabled = app.stylus == 2;
        h.stylusToggle.setChecked(stylusEnabled);
        h.stylusToggle.setEnabled(app.stylus >= 0);
        h.stylusToggle.setContentDescription(
            app.label + " low-latency stylus: " + stylusLabel(app.stylus));
        h.stylusToggle.setOnClickListener(
            v -> {
              h.stylusToggle.setChecked(stylusEnabled);
              setStylus(app, !stylusEnabled);
            });
        h.stylusState.setText((wide ? "" : "Pen: ") + stylusLabel(app.stylus));
        h.stylusState.setTextColor(
            c.getColor(
                app.stylus < 0
                    ? color.op_text_muted
                    : app.stylus == 1
                        ? color.op_warning
                        : stylusEnabled ? color.op_success : color.op_text_muted));

        boolean enabled = app.audio == 2;
        h.audioToggle.setChecked(enabled);
        h.audioToggle.setEnabled(app.audio >= 0);
        h.audioToggle.setContentDescription(
            app.label + " low-latency audio: " + eligibility(app.audio));
        h.audioToggle.setOnClickListener(
            v -> {
              h.audioToggle.setChecked(enabled);
              setAudio(app, !enabled);
            });
        h.audioState.setText((wide ? "" : "Audio: ") + eligibility(app.audio));
        h.audioState.setTextColor(
            c.getColor(
                app.audio < 0
                    ? color.op_text_muted
                    : app.audio == 1
                        ? color.op_warning
                        : enabled ? color.op_success : color.op_text_muted));
        return row;
      }
    }
  }

  private static String stylusLabel(int n) {
    return n == 2 ? "On" : n == 1 ? "Partial" : n == 0 ? "Off" : "Native/N/A";
  }

  private static String rate(int mode) {
    for (int i = 0; i < RATE_MODES.length; i++) if (RATE_MODES[i] == mode) return RATE_LABELS[i];
    return RATE_LABELS[0];
  }

  private static String eligibility(int n) {
    return n == 2 ? "Allowed" : n == 1 ? "Partly allowed" : n == 0 ? "Off" : "Unavailable";
  }
}
