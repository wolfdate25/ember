// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot;

import android.app.*;
import android.content.Context;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.database.Cursor;
import android.net.Uri;
import android.os.Bundle;
import android.provider.OpenableColumns;
import android.view.*;
import android.widget.*;
import dev.mokomis.oppopilot.core.*;
import dev.mokomis.oppopilot.core.R.color;
import java.io.*;
import java.util.*;
import java.util.concurrent.*;
import java.util.function.Consumer;

/** Navigation and operation hosting only. Device behavior lives in feature modules. */
public final class MainActivity extends Activity implements FeatureHost {
  private static final int REQ_PICK_FILE = 4101;
  private static final long MAX_PICKED_BYTES = 48L * 1024 * 1024;
  private final RootExecutor root = new RootExecutor();
  private final ExecutorService worker = Executors.newSingleThreadExecutor();
  private final List<Feature> features = FeatureRegistry.all();
  private final List<NavItem> navigation = new ArrayList<>();
  private FrameLayout frame, content, shield;
  private ProgressBar loadingBar;
  private TextView operation;
  /** The setup checklist while it is on screen, so it can re-check when the user comes back. */
  private SetupChecklist setup;
  private boolean busy;
  private int selected;
  private int pageGeneration;
  private int activeLoads;
  /** Saved changes that only apply after a soft reboot, in the order they were made. */
  private final Set<String> pendingReboot = new LinkedHashSet<>();
  private LinearLayout rebootBanner;
  private TextView rebootBannerText;
  private final List<View> rebootBadges = new ArrayList<>();
  private Consumer<PickedFile> pendingFilePick;

  @Override
  protected void attachBaseContext(Context base) {
    super.attachBaseContext(base);
    applyOverrideConfiguration(ThemePreference.override(base));
  }

  @Override
  public void onCreate(Bundle state) {
    super.onCreate(state);
    selected = state == null ? 0 : Math.min(state.getInt("page", 0), features.size() - 1);
    if (state != null && state.getStringArrayList("pendingReboot") != null)
      pendingReboot.addAll(state.getStringArrayList("pendingReboot"));
    frame = new FrameLayout(this);
    frame.setBackgroundColor(ink(color.op_background));
    frame.setOnApplyWindowInsetsListener(
        (v, insets) -> {
          android.graphics.Insets b =
              insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
          v.setPadding(b.left, b.top, b.right, b.bottom);
          return insets;
        });
    setContentView(frame);
    if (SetupChecklist.needed(this)) showSetup();
    else showMain();
  }

  /** Shows the read-only setup checklist; Proceed returns to the main screens. */
  void showSetup() {
    if (busy) return;
    frame.removeAllViews();
    navigation.clear();
    setup = new SetupChecklist(this, root, worker, features, this::showMain);
    frame.addView(setup.view(), new FrameLayout.LayoutParams(-1, -1));
  }

  @Override
  protected void onPause() {
    super.onPause();
    if (setup != null) setup.left();
  }

  @Override
  protected void onResume() {
    super.onResume();
    if (setup != null) setup.returned();
  }

  private void showMain() {
    setup = null;
    frame.removeAllViews();
    navigation.clear();
    rebootBadges.clear();
    boolean wide = Views.wide(this);
    LinearLayout shell = new LinearLayout(this);
    shell.setOrientation(wide ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
    FrameLayout contentHolder = new FrameLayout(this);
    content = new FrameLayout(this);
    contentHolder.addView(content, new FrameLayout.LayoutParams(-1, -1));
    loadingBar = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
    loadingBar.setIndeterminate(true);
    loadingBar.setIndeterminateTintList(ColorStateList.valueOf(ink(color.op_primary)));
    loadingBar.setVisibility(View.GONE);
    contentHolder.addView(
        loadingBar, new FrameLayout.LayoutParams(-1, Views.dp(this, 4), Gravity.TOP));
    if (wide) {
      shell.addView(rail(), new LinearLayout.LayoutParams(Views.dp(this, 100), -1));
      View edge = new View(this);
      edge.setBackgroundColor(ink(color.op_outline));
      shell.addView(edge, new LinearLayout.LayoutParams(Math.max(1, Views.dp(this, 1)), -1));
      shell.addView(contentHolder, new LinearLayout.LayoutParams(0, -1, 1));
    } else {
      shell.addView(topBar());
      shell.addView(tabs());
      shell.addView(contentHolder, new LinearLayout.LayoutParams(-1, 0, 1));
    }
    frame.addView(shell, new FrameLayout.LayoutParams(-1, -1));
    frame.addView(rebootBanner());
    frame.addView(shield(), new FrameLayout.LayoutParams(-1, -1));
    render();
    updateRebootHints(false);
  }

  private int ink(int res) {
    return getColor(res);
  }

  // ---- Navigation ----

  private View rail() {
    LinearLayout rail = new LinearLayout(this);
    rail.setOrientation(LinearLayout.VERTICAL);
    rail.setGravity(Gravity.CENTER_HORIZONTAL);
    rail.setPadding(0, Views.dp(this, 16), 0, Views.dp(this, 12));
    ImageView logo = new ImageView(this);
    logo.setImageResource(R.drawable.ic_ember);
    logo.setContentDescription("Ember");
    LinearLayout.LayoutParams lp =
        new LinearLayout.LayoutParams(Views.dp(this, 40), Views.dp(this, 40));
    lp.setMargins(0, 0, 0, Views.dp(this, 16));
    rail.addView(logo, lp);
    LinearLayout items = new LinearLayout(this);
    items.setOrientation(LinearLayout.VERTICAL);
    for (int i = 0; i < features.size(); i++) items.addView(navItem(i, true));
    ScrollView scroll = new ScrollView(this);
    scroll.setVerticalScrollBarEnabled(false);
    scroll.addView(items);
    rail.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
    rail.addView(softRebootItem());
    rail.addView(themeToggle());
    return rail;
  }

  private View topBar() {
    LinearLayout bar = new LinearLayout(this);
    bar.setGravity(Gravity.CENTER_VERTICAL);
    bar.setPadding(Views.dp(this, 16), Views.dp(this, 6), Views.dp(this, 4), 0);
    ImageView logo = new ImageView(this);
    logo.setImageResource(R.drawable.ic_ember);
    LinearLayout.LayoutParams lp =
        new LinearLayout.LayoutParams(Views.dp(this, 28), Views.dp(this, 28));
    lp.setMargins(0, 0, Views.dp(this, 10), 0);
    bar.addView(logo, lp);
    TextView brand = new TextView(this);
    brand.setText("Ember");
    brand.setTextSize(Views.TITLE);
    brand.setTypeface(Views.medium());
    brand.setTextColor(ink(color.op_text));
    bar.addView(brand, new LinearLayout.LayoutParams(0, -2, 1));
    FrameLayout reboot = new FrameLayout(this);
    reboot.addView(
        Views.iconButton(
            this,
            dev.mokomis.oppopilot.core.R.drawable.op_ic_soft_reboot,
            "Soft reboot",
            this::offerSoftReboot));
    reboot.addView(badge(), badgeParams());
    bar.addView(reboot);
    bar.addView(themeToggle());
    return bar;
  }

  private View tabs() {
    HorizontalScrollView scroll = new HorizontalScrollView(this);
    scroll.setHorizontalScrollBarEnabled(false);
    LinearLayout row = new LinearLayout(this);
    row.setPadding(Views.dp(this, 12), Views.dp(this, 4), Views.dp(this, 12), Views.dp(this, 8));
    for (int i = 0; i < features.size(); i++) row.addView(navItem(i, false));
    scroll.addView(row);
    return scroll;
  }

  private View themeToggle() {
    boolean dark = ThemePreference.dark(this);
    return Views.iconButton(
        this,
        dark ? dev.mokomis.oppopilot.core.R.drawable.op_ic_light_mode : dev.mokomis.oppopilot.core.R.drawable.op_ic_dark_mode,
        dark ? "Switch to light theme" : "Switch to dark theme",
        () -> {
          if (busy) return;
          ThemePreference.setDark(this, !dark);
          recreate();
        });
  }

  // ---- Soft reboot ----

  /** Rail entry: always available, so many settings can be changed before one soft reboot. */
  private View softRebootItem() {
    LinearLayout item = new LinearLayout(this);
    item.setOrientation(LinearLayout.VERTICAL);
    item.setGravity(Gravity.CENTER);
    FrameLayout indicator = new FrameLayout(this);
    ImageView icon = new ImageView(this);
    icon.setImageResource(dev.mokomis.oppopilot.core.R.drawable.op_ic_soft_reboot);
    icon.setImageTintList(ColorStateList.valueOf(ink(color.op_text_secondary)));
    indicator.addView(
        icon, new FrameLayout.LayoutParams(Views.dp(this, 24), Views.dp(this, 24), Gravity.CENTER));
    indicator.addView(badge(), badgeParams());
    item.addView(indicator, new LinearLayout.LayoutParams(Views.dp(this, 56), Views.dp(this, 32)));
    TextView label = new TextView(this);
    label.setText("Soft reboot");
    label.setTextSize(12);
    label.setGravity(Gravity.CENTER);
    label.setTextColor(ink(color.op_text_secondary));
    label.setPadding(Views.dp(this, 4), Views.dp(this, 4), Views.dp(this, 4), 0);
    item.addView(label, new LinearLayout.LayoutParams(-1, -2));
    item.setPadding(0, Views.dp(this, 6), 0, Views.dp(this, 6));
    item.setBackground(
        new android.graphics.drawable.RippleDrawable(
            ColorStateList.valueOf(ink(color.op_outline)), null, Views.rounded(this, 0xffffffff, 16)));
    item.setContentDescription("Soft reboot");
    item.setOnClickListener(v -> offerSoftReboot());
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.setMargins(0, Views.dp(this, 4), 0, Views.dp(this, 4));
    item.setLayoutParams(lp);
    return item;
  }

  /** Small dot shown on the soft-reboot buttons while changes are waiting for one. */
  private View badge() {
    View dot = new View(this);
    dot.setBackground(Views.rounded(this, ink(color.op_primary), 5));
    dot.setVisibility(View.GONE);
    rebootBadges.add(dot);
    return dot;
  }

  private FrameLayout.LayoutParams badgeParams() {
    FrameLayout.LayoutParams p =
        new FrameLayout.LayoutParams(Views.dp(this, 10), Views.dp(this, 10), Gravity.TOP | Gravity.END);
    p.setMargins(0, Views.dp(this, 4), Views.dp(this, 8), 0);
    return p;
  }

  /**
   * Brief notice at the top: one line, gone by itself after a few seconds or on a tap. Nothing has to
   * be dismissed; the dot on the side bar's Soft reboot button is the lasting reminder.
   */
  private View rebootBanner() {
    rebootBanner = new LinearLayout(this);
    rebootBanner.setGravity(Gravity.CENTER_VERTICAL);
    rebootBanner.setBackground(Views.rounded(this, ink(color.op_surface_high), 20));
    rebootBanner.setElevation(Views.dp(this, 4));
    rebootBanner.setPadding(Views.dp(this, 16), Views.dp(this, 6), Views.dp(this, 6), Views.dp(this, 6));
    rebootBannerText = new TextView(this);
    rebootBannerText.setTextSize(Views.CAPTION + 1);
    rebootBannerText.setTextColor(ink(color.op_text));
    rebootBannerText.setMaxLines(1);
    rebootBannerText.setEllipsize(android.text.TextUtils.TruncateAt.END);
    rebootBannerText.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    rebootBanner.addView(rebootBannerText, new LinearLayout.LayoutParams(0, -2, 1));
    TextView now = new TextView(this);
    now.setText("Soft reboot");
    now.setTextSize(Views.CAPTION + 1);
    now.setTypeface(Views.medium());
    now.setTextColor(ink(color.op_primary));
    now.setPadding(Views.dp(this, 12), Views.dp(this, 8), Views.dp(this, 12), Views.dp(this, 8));
    now.setOnClickListener(v -> { slideBanner(false); offerSoftReboot(); });
    rebootBanner.addView(now);
    rebootBanner.setOnClickListener(v -> slideBanner(false));
    FrameLayout.LayoutParams p =
        new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL);
    p.setMargins(Views.dp(this, 16), Views.dp(this, 10), Views.dp(this, 16), 0);
    rebootBanner.setLayoutParams(p);
    rebootBanner.setVisibility(View.GONE);
    return rebootBanner;
  }

  private final Runnable hideBanner = () -> slideBanner(false);

  private void slideBanner(boolean show) {
    if (rebootBanner == null) return;
    rebootBanner.removeCallbacks(hideBanner);
    if (show) {
      rebootBanner.setVisibility(View.VISIBLE);
      rebootBanner.setAlpha(0f);
      rebootBanner.setTranslationY(-Views.dp(this, 40));
      rebootBanner.animate().alpha(1f).translationY(0).setDuration(200).start();
      rebootBanner.postDelayed(hideBanner, 4000);
    } else if (rebootBanner.getVisibility() == View.VISIBLE) {
      rebootBanner
          .animate()
          .alpha(0f)
          .translationY(-Views.dp(this, 40))
          .setDuration(180)
          .withEndAction(() -> rebootBanner.setVisibility(View.GONE))
          .start();
    }
  }

  /** Updates the badges; shows the notice only when a new kind of change was just added. */
  private void updateRebootHints(boolean announce) {
    for (View dot : rebootBadges) dot.setVisibility(pendingReboot.isEmpty() ? View.GONE : View.VISIBLE);
    if (rebootBannerText != null)
      rebootBannerText.setText(
          "Saved · applies at your next soft reboot (" + String.join(", ", pendingReboot) + ")");
    if (announce && !pendingReboot.isEmpty()) slideBanner(true);
  }

  private String pendingText() {
    return pendingReboot.isEmpty() ? null : "Applies: " + String.join(", ", pendingReboot) + ".";
  }

  private void offerSoftReboot() {
    if (busy) return;
    SoftReboot.offer(this, pendingText());
  }

  @Override
  public void softRebootPending(String reason) {
    runOnUiThread(
        () -> {
          if (isDestroyed()) return;
          boolean added = pendingReboot.add(reason);
          updateRebootHints(added);
        });
  }

  /** Rail item (icon above label) on tablets, chip (icon beside label) on phones. */
  private View navItem(int page, boolean rail) {
    Feature feature = features.get(page);
    LinearLayout item = new LinearLayout(this);
    item.setOrientation(rail ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
    item.setGravity(Gravity.CENTER);
    ImageView icon = new ImageView(this);
    icon.setImageResource(feature.icon() != 0 ? feature.icon() : dev.mokomis.oppopilot.core.R.drawable.op_ic_info);
    TextView label = new TextView(this);
    label.setText(feature.title());
    label.setTextSize(rail ? 12 : 14);
    label.setGravity(Gravity.CENTER);
    label.setMaxLines(2);
    LinearLayout.LayoutParams ip;
    if (rail) {
      FrameLayout indicator = new FrameLayout(this);
      indicator.addView(
          icon,
          new FrameLayout.LayoutParams(Views.dp(this, 24), Views.dp(this, 24), Gravity.CENTER));
      item.addView(
          indicator, new LinearLayout.LayoutParams(Views.dp(this, 56), Views.dp(this, 32)));
      label.setPadding(Views.dp(this, 4), Views.dp(this, 4), Views.dp(this, 4), 0);
      item.addView(label, new LinearLayout.LayoutParams(-1, -2));
      item.setPadding(0, Views.dp(this, 6), 0, Views.dp(this, 6));
      ip = new LinearLayout.LayoutParams(-1, -2);
      ip.setMargins(0, Views.dp(this, 2), 0, Views.dp(this, 2));
      navigation.add(new NavItem(item, indicator, icon, label));
    } else {
      item.addView(icon, new LinearLayout.LayoutParams(Views.dp(this, 18), Views.dp(this, 18)));
      label.setPadding(Views.dp(this, 8), 0, 0, 0);
      item.addView(label);
      item.setPadding(Views.dp(this, 14), 0, Views.dp(this, 16), 0);
      ip = new LinearLayout.LayoutParams(-2, Views.dp(this, 40));
      ip.setMargins(0, 0, Views.dp(this, 8), 0);
      navigation.add(new NavItem(item, item, icon, label));
    }
    item.setLayoutParams(ip);
    item.setContentDescription(feature.title());
    item.setOnClickListener(
        v -> {
          if (!busy && selected != page) {
            selected = page;
            render();
          }
        });
    return item;
  }

  private static final class NavItem {
    final View item, indicator;
    final ImageView icon;
    final TextView label;

    NavItem(View item, View indicator, ImageView icon, TextView label) {
      this.item = item;
      this.indicator = indicator;
      this.icon = icon;
      this.label = label;
    }
  }

  private void render() {
    for (int i = 0; i < navigation.size(); i++) {
      NavItem nav = navigation.get(i);
      boolean on = i == selected;
      boolean chip = nav.indicator == nav.item;
      int fill =
          on ? ink(color.op_primary_container) : chip ? ink(color.op_surface_high) : 0;
      nav.indicator.setBackground(Views.rounded(this, fill, chip ? 20 : 16));
      ColorStateList ripple = ColorStateList.valueOf(ink(color.op_outline));
      if (chip)
        nav.item.setForeground(
            new android.graphics.drawable.RippleDrawable(
                ripple, null, Views.rounded(this, 0xffffffff, 20)));
      else
        nav.item.setBackground(
            new android.graphics.drawable.RippleDrawable(
                ripple, null, Views.rounded(this, 0xffffffff, 16)));
      nav.icon.setImageTintList(
          ColorStateList.valueOf(
              ink(on ? color.op_on_primary_container : color.op_text_secondary)));
      int text =
          !on ? color.op_text_secondary : chip ? color.op_on_primary_container : color.op_text;
      nav.label.setTextColor(ink(text));
      nav.label.setTypeface(on ? Views.medium() : android.graphics.Typeface.DEFAULT);
      nav.item.setSelected(on);
    }
    pageGeneration++;
    content.removeAllViews();
    content.addView(features.get(selected).createPage(this, this));
  }

  public void openFeature(String id) {
    if (busy) return;
    for (int i = 0; i < features.size(); i++) {
      if (features.get(i).id().equals(id)) {
        selected = i;
        render();
        return;
      }
    }
  }

  // ---- Operations ----

  private View shield() {
    shield = new FrameLayout(this);
    shield.setBackgroundColor(ink(color.op_scrim));
    shield.setClickable(true);
    shield.setFocusable(true);
    LinearLayout card = new LinearLayout(this);
    card.setOrientation(LinearLayout.VERTICAL);
    card.setGravity(Gravity.CENTER_HORIZONTAL);
    card.setBackground(Views.rounded(this, ink(color.op_surface_high), 24));
    card.setPadding(
        Views.dp(this, 28), Views.dp(this, 24), Views.dp(this, 28), Views.dp(this, 22));
    ProgressBar progress = new ProgressBar(this);
    progress.setIndeterminateTintList(ColorStateList.valueOf(ink(color.op_primary)));
    card.addView(progress, new LinearLayout.LayoutParams(Views.dp(this, 44), Views.dp(this, 44)));
    operation = new TextView(this);
    operation.setTextSize(Views.HEADING);
    operation.setTypeface(Views.medium());
    operation.setTextColor(ink(color.op_text));
    operation.setGravity(Gravity.CENTER);
    operation.setPadding(0, Views.dp(this, 16), 0, Views.dp(this, 4));
    operation.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    card.addView(operation);
    TextView hint = new TextView(this);
    hint.setText("Keep Ember open until this finishes.");
    hint.setTextSize(Views.CAPTION);
    hint.setTextColor(ink(color.op_text_muted));
    hint.setGravity(Gravity.CENTER);
    card.addView(hint);
    shield.addView(card, new FrameLayout.LayoutParams(Views.dp(this, 300), -2, Gravity.CENTER));
    shield.setVisibility(View.GONE);
    return shield;
  }

  private void setBusy(boolean value) {
    busy = value;
    for (NavItem nav : navigation) {
      nav.item.setEnabled(!value);
      nav.item.setAlpha(value ? 0.5f : 1f);
    }
    shield.setVisibility(value ? View.VISIBLE : View.GONE);
  }

  public RootExecutor root() {
    return root;
  }

  @Override
  public <T> void load(String label, Callable<T> work, Consumer<T> done) {
    final int gen = pageGeneration;
    activeLoads++;
    updateLoadingBar();
    worker.execute(
        () -> {
          try {
            T result = work.call();
            runOnUiThread(
                () -> {
                  activeLoads = Math.max(0, activeLoads - 1);
                  updateLoadingBar();
                  if (isDestroyed() || pageGeneration != gen) return;
                  done.accept(result);
                });
          } catch (Exception e) {
            runOnUiThread(
                () -> {
                  activeLoads = Math.max(0, activeLoads - 1);
                  updateLoadingBar();
                  if (isDestroyed() || pageGeneration != gen) return;
                  String reason = e.getMessage() == null ? e.toString() : e.getMessage();
                  new AlertDialog.Builder(this)
                      .setTitle("Couldn't finish: " + label)
                      .setMessage(reason)
                      .setPositiveButton("OK", null)
                      .show();
                });
          }
        });
  }

  private void updateLoadingBar() {
    if (loadingBar != null) {
      loadingBar.setVisibility(activeLoads > 0 && !busy ? View.VISIBLE : View.GONE);
    }
  }

  public <T> void task(String label, Callable<T> work, Consumer<T> done) {
    if (busy) return;
    setBusy(true);
    operation.setText(label + "…");
    worker.execute(
        () -> {
          try {
            T result = work.call();
            record(label, "completed");
            runOnUiThread(
                () -> {
                  if (isDestroyed()) return;
                  setBusy(false);
                  done.accept(result);
                });
          } catch (Exception e) {
            record(label, "failed");
            runOnUiThread(
                () -> {
                  if (isDestroyed()) return;
                  setBusy(false);
                  String reason = e.getMessage() == null ? e.toString() : e.getMessage();
                  new AlertDialog.Builder(this)
                      .setTitle("Couldn't finish: " + label)
                      .setMessage(
                          reason
                              + "\n\nRefresh the page to see the current state before trying"
                              + " again. If a driver or service change was interrupted, open"
                              + " Recovery first.")
                      .setPositiveButton("OK", null)
                      .show();
                });
          }
        });
  }

  private void record(String label, String outcome) {
    android.content.SharedPreferences prefs = getSharedPreferences("operations", MODE_PRIVATE);
    String prior = prefs.getString("history", "");
    String entry =
        new java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US).format(new Date())
            + " · "
            + label
            + " · "
            + outcome
            + "\n";
    String history = entry + prior;
    prefs
        .edit()
        .putString("history", history.substring(0, Math.min(history.length(), 6000)))
        .apply();
  }

  public void confirm(String title, String message, String action, Runnable run) {
    if (!busy)
      new AlertDialog.Builder(this)
          .setTitle(title)
          .setMessage(message)
          .setNegativeButton("Cancel", null)
          .setPositiveButton(action, (d, w) -> run.run())
          .show();
  }

  public void showApp(String pkg) {
    android.content.Intent intent = getPackageManager().getLaunchIntentForPackage(pkg);
    if (intent != null) startActivity(intent);
    else message("App is not available to launch.");
  }

  public void message(String text) {
    Toast.makeText(this, text, Toast.LENGTH_LONG).show();
  }

  @Override
  public void pickFile(Consumer<PickedFile> onPicked) {
    if (busy || onPicked == null) return;
    pendingFilePick = onPicked;
    Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
    intent.addCategory(Intent.CATEGORY_OPENABLE);
    intent.setType("*/*");
    try {
      startActivityForResult(intent, REQ_PICK_FILE);
    } catch (Exception e) {
      pendingFilePick = null;
      message("No file picker available.");
    }
  }

  @Override
  protected void onActivityResult(int requestCode, int resultCode, Intent data) {
    super.onActivityResult(requestCode, resultCode, data);
    if (requestCode != REQ_PICK_FILE) return;
    Consumer<PickedFile> cb = pendingFilePick;
    pendingFilePick = null;
    if (cb == null || resultCode != RESULT_OK || data == null || data.getData() == null) return;
    Uri uri = data.getData();
    task(
        "Reading chosen file",
        () -> copyPickedFile(uri),
        cb);
  }

  private PickedFile copyPickedFile(Uri uri) throws IOException {
    String name = "font.ttf";
    try (Cursor c = getContentResolver().query(uri, new String[] {OpenableColumns.DISPLAY_NAME}, null, null, null)) {
      if (c != null && c.moveToFirst() && c.getString(0) != null && !c.getString(0).trim().isEmpty()) {
        name = c.getString(0).trim();
      }
    } catch (Exception ignored) {
    }
    File out = new File(getCacheDir(), "picked_font.bin");
    long total = 0;
    try (InputStream in = getContentResolver().openInputStream(uri);
        OutputStream os = new FileOutputStream(out)) {
      if (in == null) throw new IOException("Could not open the chosen file.");
      byte[] buf = new byte[16384];
      int n;
      while ((n = in.read(buf)) > 0) {
        total += n;
        if (total > MAX_PICKED_BYTES) {
          throw new IOException("Font file is larger than 48 MB.");
        }
        os.write(buf, 0, n);
      }
    }
    if (total == 0) throw new IOException("The chosen file is empty.");
    return new PickedFile(name, out);
  }

  @Override
  protected void onSaveInstanceState(Bundle state) {
    state.putInt("page", selected);
    state.putStringArrayList("pendingReboot", new ArrayList<>(pendingReboot));
    super.onSaveInstanceState(state);
  }

  @Override
  protected void onDestroy() {
    worker.shutdown();
    super.onDestroy();
  }
}
