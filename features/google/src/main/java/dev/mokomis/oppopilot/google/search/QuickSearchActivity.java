// SPDX-License-Identifier: GPL-3.0-only
package dev.mokomis.oppopilot.google.search;

import android.app.Activity;
import android.content.*;
import android.content.pm.*;
import android.graphics.*;
import android.graphics.drawable.*;
import android.net.Uri;
import android.os.*;
import android.provider.Settings;
import android.text.*;
import android.util.TypedValue;
import android.view.*;
import android.view.inputmethod.*;
import android.widget.*;
import dev.mokomis.oppopilot.google.R;
import java.util.*;
import java.util.concurrent.*;

/**
 * Built-in translucent Spotlight Global Search inside Ember. Runs in its own recents-excluded
 * task ({@code taskAffinity=".search"}) so launching Search never opens Ember's management UI.
 */
public final class QuickSearchActivity extends Activity {
  private static final String PREF_USAGE = "quick_search_usage";
  private static final int MAX_APPS_SHOWN = 8;
  private static final int MAX_RECENT_GRID = 10;
  private static final long APP_CACHE_TTL_MS = 5 * 60 * 1000L;

  private static volatile List<AppItem> cachedApps = Collections.emptyList();
  private static volatile long cachedAtMs = 0L;
  private static volatile boolean packageReceiverRegistered = false;
  private static final Map<String, Drawable> ICON_CACHE = new ConcurrentHashMap<>();

  private final ExecutorService executor = Executors.newSingleThreadExecutor();
  private final Handler main = new Handler(Looper.getMainLooper());
  private volatile List<AppItem> allApps = cachedApps;

  private EditText input;
  private ImageButton clearBtn;
  private LinearLayout resultsBox;
  private Runnable topAction;

  private static final class AppItem {
    final String pkg;
    final String activity;
    final String label;
    final int launchCount;
    final long lastUsed;

    AppItem(String pkg, String activity, String label, int launchCount, long lastUsed) {
      this.pkg = pkg;
      this.activity = activity;
      this.label = label;
      this.launchCount = launchCount;
      this.lastUsed = lastUsed;
    }
  }

  @Override
  protected void onCreate(Bundle savedInstanceState) {
    super.onCreate(savedInstanceState);
    if (Build.VERSION.SDK_INT >= 31) {
      try {
        getWindow().setBackgroundBlurRadius(36);
      } catch (Throwable ignored) {
      }
    }
    setContentView(buildUi());
    ensurePackageWatcher();
    if (!allApps.isEmpty()) renderResults("");
    loadAppsAsync(false);
    focusKeyboard();
  }

  @Override
  protected void onNewIntent(Intent intent) {
    super.onNewIntent(intent);
    setIntent(intent);
    allApps = cachedApps;
    if (input != null) {
      input.setText("");
      focusKeyboard();
    }
    if (!allApps.isEmpty()) renderResults("");
    loadAppsAsync(false);
  }

  private void ensurePackageWatcher() {
    if (packageReceiverRegistered) return;
    synchronized (QuickSearchActivity.class) {
      if (packageReceiverRegistered) return;
      try {
        IntentFilter filter = new IntentFilter();
        filter.addAction(Intent.ACTION_PACKAGE_ADDED);
        filter.addAction(Intent.ACTION_PACKAGE_REMOVED);
        filter.addAction(Intent.ACTION_PACKAGE_CHANGED);
        filter.addAction(Intent.ACTION_PACKAGE_REPLACED);
        filter.addDataScheme("package");
        BroadcastReceiver watcher =
            new BroadcastReceiver() {
              @Override
              public void onReceive(Context context, Intent intent) {
                cachedAtMs = 0L;
                ICON_CACHE.clear();
              }
            };
        if (Build.VERSION.SDK_INT >= 33) {
          getApplicationContext().registerReceiver(watcher, filter, Context.RECEIVER_EXPORTED);
        } else {
          getApplicationContext().registerReceiver(watcher, filter);
        }
        packageReceiverRegistered = true;
      } catch (Throwable ignored) {
      }
    }
  }

  @Override
  protected void onDestroy() {
    executor.shutdownNow();
    super.onDestroy();
  }

  private View buildUi() {
    FrameLayout root = new FrameLayout(this);
    root.setBackgroundColor(getColor(R.color.gs_scrim));
    root.setOnClickListener(v -> closeInstant());
    root.setOnApplyWindowInsetsListener(
        (v, insets) -> {
          Insets sys =
              insets.getInsets(
                  WindowInsets.Type.systemBars()
                      | WindowInsets.Type.displayCutout()
                      | WindowInsets.Type.ime());
          v.setPadding(sys.left + dp(16), sys.top + dp(28), sys.right + dp(16), sys.bottom + dp(16));
          return insets;
        });

    LinearLayout card =
        new LinearLayout(this) {
          @Override
          protected void onMeasure(int widthSpec, int heightSpec) {
            int max = dp(640);
            int w = MeasureSpec.getSize(widthSpec);
            if (w > max) widthSpec = MeasureSpec.makeMeasureSpec(max, MeasureSpec.EXACTLY);
            super.onMeasure(widthSpec, heightSpec);
          }
        };
    card.setOrientation(LinearLayout.VERTICAL);
    GradientDrawable cardBg = rounded(getColor(R.color.gs_surface), 24);
    cardBg.setStroke(Math.max(1, dp(1)), getColor(R.color.gs_outline));
    card.setBackground(cardBg);
    card.setElevation(dp(12));
    card.setPadding(dp(16), dp(14), dp(16), dp(14));
    card.setClickable(true);

    LinearLayout bar = new LinearLayout(this);
    bar.setOrientation(LinearLayout.HORIZONTAL);
    bar.setGravity(Gravity.CENTER_VERTICAL);
    bar.setBackground(rounded(getColor(R.color.gs_surface_field), 16));
    bar.setPadding(dp(14), dp(4), dp(8), dp(4));

    ImageView searchIcon = new ImageView(this);
    searchIcon.setImageResource(R.drawable.gs_ic_search);
    searchIcon.setImageTintList(
        android.content.res.ColorStateList.valueOf(getColor(R.color.gs_accent)));
    bar.addView(searchIcon, new LinearLayout.LayoutParams(dp(22), dp(22)));

    input = new EditText(this);
    input.setHint("앱, 초성(ㄴㅍ), 설정, 수식, 웹 검색...");
    input.setHintTextColor(getColor(R.color.gs_text_secondary));
    input.setTextColor(getColor(R.color.gs_text_primary));
    input.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
    input.setSingleLine(true);
    input.setBackground(null);
    input.setImeOptions(EditorInfo.IME_ACTION_SEARCH | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
    input.setPadding(dp(12), dp(10), dp(8), dp(10));
    input.addTextChangedListener(
        new TextWatcher() {
          @Override
          public void beforeTextChanged(CharSequence s, int start, int count, int after) {}

          @Override
          public void onTextChanged(CharSequence s, int start, int before, int count) {}

          @Override
          public void afterTextChanged(Editable s) {
            String q = s.toString();
            clearBtn.setVisibility(q.isEmpty() ? View.GONE : View.VISIBLE);
            renderResults(q);
          }
        });
    input.setOnEditorActionListener(
        (v, actionId, event) -> {
          if (actionId == EditorInfo.IME_ACTION_SEARCH
              || actionId == EditorInfo.IME_ACTION_GO
              || (event != null
                  && event.getKeyCode() == KeyEvent.KEYCODE_ENTER
                  && event.getAction() == KeyEvent.ACTION_DOWN)) {
            if (topAction != null) topAction.run();
            return true;
          }
          return false;
        });
    bar.addView(input, new LinearLayout.LayoutParams(0, -2, 1));

    clearBtn = new ImageButton(this);
    clearBtn.setImageResource(android.R.drawable.ic_menu_close_clear_cancel);
    clearBtn.setImageTintList(
        android.content.res.ColorStateList.valueOf(getColor(R.color.gs_text_secondary)));
    clearBtn.setBackground(null);
    clearBtn.setContentDescription("지우기");
    clearBtn.setVisibility(View.GONE);
    clearBtn.setOnClickListener(v -> input.setText(""));
    bar.addView(clearBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

    card.addView(bar, new LinearLayout.LayoutParams(-1, -2));

    ScrollView scroll = new ScrollView(this);
    scroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
    resultsBox = new LinearLayout(this);
    resultsBox.setOrientation(LinearLayout.VERTICAL);
    resultsBox.setPadding(0, dp(10), 0, dp(2));
    scroll.addView(resultsBox, new FrameLayout.LayoutParams(-1, -2));
    card.addView(scroll, new LinearLayout.LayoutParams(-1, -2));

    root.addView(
        card, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP | Gravity.CENTER_HORIZONTAL));
    return root;
  }

  private void focusKeyboard() {
    input.requestFocus();
    input.postDelayed(
        () -> {
          InputMethodManager imm = (InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
          if (imm != null) imm.showSoftInput(input, InputMethodManager.SHOW_IMPLICIT);
        },
        40);
  }

  private void closeInstant() {
    finish();
    overridePendingTransition(0, 0);
  }

  private void loadAppsAsync(boolean force) {
    final boolean fresh =
        !force
            && !cachedApps.isEmpty()
            && (System.currentTimeMillis() - cachedAtMs) < APP_CACHE_TTL_MS;
    if (fresh) {
      allApps = cachedApps;
      return;
    }
    executor.execute(
        () -> {
          PackageManager pm = getPackageManager();
          Intent mainIntent = new Intent(Intent.ACTION_MAIN);
          mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
          List<ResolveInfo> resolved = pm.queryIntentActivities(mainIntent, 0);
          SharedPreferences prefs = getSharedPreferences(PREF_USAGE, MODE_PRIVATE);
          List<AppItem> list = new ArrayList<>(resolved.size());
          Set<String> seen = new HashSet<>();
          for (ResolveInfo ri : resolved) {
            ActivityInfo ai = ri.activityInfo;
            if (ai == null) continue;
            String key = ai.packageName + "/" + ai.name;
            if (!seen.add(key)) continue;
            CharSequence rawLabel = ri.loadLabel(pm);
            String label = rawLabel == null ? ai.packageName : rawLabel.toString().trim();
            int count = prefs.getInt("c_" + ai.packageName, 0);
            long last = prefs.getLong("t_" + ai.packageName, 0L);
            list.add(new AppItem(ai.packageName, ai.name, label, count, last));
          }
          sortByUsage(list);
          List<AppItem> snapshot = Collections.unmodifiableList(list);
          cachedApps = snapshot;
          cachedAtMs = System.currentTimeMillis();
          allApps = snapshot;
          main.post(() -> renderResults(input == null ? "" : input.getText().toString()));
        });
  }

  private static void sortByUsage(List<AppItem> list) {
    list.sort(
        (a, b) -> {
          int c = Long.compare(b.lastUsed, a.lastUsed);
          if (c != 0) return c;
          c = Integer.compare(b.launchCount, a.launchCount);
          if (c != 0) return c;
          return a.label.compareToIgnoreCase(b.label);
        });
  }

  private void renderResults(String rawQuery) {
    if (resultsBox == null) return;
    resultsBox.removeAllViews();
    topAction = null;
    String q = rawQuery == null ? "" : rawQuery.trim();

    if (q.isEmpty()) {
      renderEmptyState();
      return;
    }

    String calc = ExpressionEvaluator.evaluate(q);
    if (calc != null) {
      Runnable copyCalc =
          () -> {
            android.content.ClipboardManager cm =
                (android.content.ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm != null) cm.setPrimaryClip(ClipData.newPlainText("calc", calc));
            Toast.makeText(this, "복사됨: " + calc, Toast.LENGTH_SHORT).show();
            closeInstant();
          };
      if (topAction == null) topAction = copyCalc;
      addCalcRow(q, calc, copyCalc);
    }

    List<AppItem> apps = allApps;
    List<long[]> scored = new ArrayList<>();
    for (int i = 0; i < apps.size(); i++) {
      AppItem app = apps.get(i);
      int s = KoreanMatcher.score(q, app.label, app.pkg);
      if (s > 0) {
        int boost = Math.min(12, app.launchCount * 2);
        scored.add(new long[] {i, s + boost, app.lastUsed});
      }
    }
    scored.sort(
        (a, b) -> {
          int cmp = Long.compare(b[1], a[1]);
          return cmp != 0 ? cmp : Long.compare(b[2], a[2]);
        });

    if (!scored.isEmpty()) {
      addSectionLabel("앱");
      int limit = Math.min(MAX_APPS_SHOWN, scored.size());
      for (int i = 0; i < limit; i++) {
        AppItem app = apps.get((int) scored.get(i)[0]);
        Runnable launch = () -> launchApp(app);
        if (topAction == null) topAction = launch;
        addAppRow(app, launch);
      }
    }

    List<SettingsShortcuts.Entry> settings = SettingsShortcuts.search(q);
    if (!settings.isEmpty()) {
      addSectionLabel("설정");
      for (SettingsShortcuts.Entry e : settings) {
        Runnable openSetting = () -> openSettings(e.action);
        if (topAction == null) topAction = openSetting;
        addSimpleRow(e.title, "시스템 설정 바로가기", openSetting);
      }
    }

    addSectionLabel("웹 검색");
    Runnable googleSearch = () -> openUrl("https://www.google.com/search?q=" + encode(q));
    if (topAction == null) topAction = googleSearch;
    LinearLayout pills = new LinearLayout(this);
    pills.setOrientation(LinearLayout.HORIZONTAL);
    addPill(pills, "Google", googleSearch, true);
    addPill(
        pills,
        "Naver",
        () -> openUrl("https://search.naver.com/search.naver?query=" + encode(q)),
        false);
    addPill(
        pills,
        "YouTube",
        () -> openUrl("https://www.youtube.com/results?search_query=" + encode(q)),
        false);
    addPill(pills, "Play Store", () -> openUrl("market://search?q=" + encode(q)), false);
    resultsBox.addView(pills, new LinearLayout.LayoutParams(-1, -2));
  }

  private void renderEmptyState() {
    List<AppItem> apps = allApps;
    if (apps.isEmpty()) return;

    addSectionLabel("최근 / 자주 쓰는 앱");
    int count = Math.min(MAX_RECENT_GRID, apps.size());
    int cols = 5;
    for (int i = 0; i < count; i += cols) {
      LinearLayout row = new LinearLayout(this);
      row.setOrientation(LinearLayout.HORIZONTAL);
      row.setPadding(0, dp(4), 0, dp(4));
      for (int c = 0; c < cols; c++) {
        int idx = i + c;
        if (idx < count) {
          row.addView(buildGridTile(apps.get(idx)), new LinearLayout.LayoutParams(0, -2, 1));
        } else {
          row.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        }
      }
      resultsBox.addView(row, new LinearLayout.LayoutParams(-1, -2));
    }
  }

  private View buildGridTile(AppItem app) {
    LinearLayout tile = new LinearLayout(this);
    tile.setOrientation(LinearLayout.VERTICAL);
    tile.setGravity(Gravity.CENTER_HORIZONTAL);
    tile.setPadding(dp(4), dp(6), dp(4), dp(6));
    tile.setBackground(ripple(14));
    tile.setOnClickListener(v -> launchApp(app));
    tile.setOnLongClickListener(
        v -> {
          openAppInfo(app.pkg);
          return true;
        });

    ImageView iv = new ImageView(this);
    bindAppIcon(iv, app.pkg);
    tile.addView(iv, new LinearLayout.LayoutParams(dp(44), dp(44)));

    TextView tv = new TextView(this);
    tv.setText(app.label);
    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
    tv.setTextColor(getColor(R.color.gs_text_primary));
    tv.setGravity(Gravity.CENTER);
    tv.setSingleLine(true);
    tv.setEllipsize(TextUtils.TruncateAt.END);
    tv.setPadding(0, dp(5), 0, 0);
    tile.addView(tv, new LinearLayout.LayoutParams(-1, -2));
    return tile;
  }

  private void addSectionLabel(String text) {
    TextView tv = new TextView(this);
    tv.setText(text);
    tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
    tv.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    tv.setTextColor(getColor(R.color.gs_text_secondary));
    tv.setPadding(dp(6), dp(8), dp(6), dp(4));
    resultsBox.addView(tv, new LinearLayout.LayoutParams(-1, -2));
  }

  private void addCalcRow(String expr, String value, Runnable action) {
    LinearLayout row = new LinearLayout(this);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setBackground(rounded(getColor(R.color.gs_calc_bg), 14));
    row.setPadding(dp(14), dp(12), dp(14), dp(12));
    row.setOnClickListener(v -> action.run());

    TextView eq = new TextView(this);
    eq.setText(expr + "  =");
    eq.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
    eq.setTextColor(getColor(R.color.gs_calc_fg));
    row.addView(eq, new LinearLayout.LayoutParams(0, -2, 1));

    TextView res = new TextView(this);
    res.setText(value);
    res.setTextSize(TypedValue.COMPLEX_UNIT_SP, 20);
    res.setTypeface(Typeface.create("sans-serif-medium", Typeface.BOLD));
    res.setTextColor(getColor(R.color.gs_calc_fg));
    row.addView(res, new LinearLayout.LayoutParams(-2, -2));

    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
    lp.setMargins(0, dp(2), 0, dp(6));
    resultsBox.addView(row, lp);
  }

  private void addAppRow(AppItem app, Runnable action) {
    LinearLayout row = new LinearLayout(this);
    row.setOrientation(LinearLayout.HORIZONTAL);
    row.setGravity(Gravity.CENTER_VERTICAL);
    row.setBackground(ripple(12));
    row.setPadding(dp(8), dp(8), dp(8), dp(8));
    row.setOnClickListener(v -> action.run());
    row.setOnLongClickListener(
        v -> {
          openAppInfo(app.pkg);
          return true;
        });

    ImageView iv = new ImageView(this);
    bindAppIcon(iv, app.pkg);
    LinearLayout.LayoutParams ip = new LinearLayout.LayoutParams(dp(36), dp(36));
    ip.setMargins(0, 0, dp(12), 0);
    row.addView(iv, ip);

    LinearLayout col = new LinearLayout(this);
    col.setOrientation(LinearLayout.VERTICAL);
    TextView title = new TextView(this);
    title.setText(app.label);
    title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
    title.setTextColor(getColor(R.color.gs_text_primary));
    title.setSingleLine(true);
    title.setEllipsize(TextUtils.TruncateAt.END);
    col.addView(title);

    TextView sub = new TextView(this);
    sub.setText(app.pkg);
    sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
    sub.setTextColor(getColor(R.color.gs_text_secondary));
    sub.setSingleLine(true);
    sub.setEllipsize(TextUtils.TruncateAt.END);
    col.addView(sub);

    row.addView(col, new LinearLayout.LayoutParams(0, -2, 1));
    resultsBox.addView(row, new LinearLayout.LayoutParams(-1, -2));
  }

  private void addSimpleRow(String titleText, String subtitleText, Runnable action) {
    LinearLayout row = new LinearLayout(this);
    row.setOrientation(LinearLayout.VERTICAL);
    row.setBackground(ripple(12));
    row.setPadding(dp(10), dp(9), dp(10), dp(9));
    row.setOnClickListener(v -> action.run());

    TextView title = new TextView(this);
    title.setText(titleText);
    title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 15);
    title.setTextColor(getColor(R.color.gs_text_primary));
    row.addView(title);

    TextView sub = new TextView(this);
    sub.setText(subtitleText);
    sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
    sub.setTextColor(getColor(R.color.gs_text_secondary));
    row.addView(sub);

    resultsBox.addView(row, new LinearLayout.LayoutParams(-1, -2));
  }

  private void addPill(LinearLayout row, String label, Runnable action, boolean primary) {
    TextView btn = new TextView(this);
    btn.setText(label);
    btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
    btn.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
    btn.setGravity(Gravity.CENTER);
    btn.setTextColor(getColor(primary ? R.color.gs_on_accent : R.color.gs_text_primary));
    btn.setBackground(
        new RippleDrawable(
            android.content.res.ColorStateList.valueOf(0x33000000),
            rounded(getColor(primary ? R.color.gs_accent : R.color.gs_surface_chip), 12),
            null));
    btn.setPadding(dp(10), dp(10), dp(10), dp(10));
    btn.setOnClickListener(v -> action.run());
    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, -2, 1);
    lp.setMargins(dp(3), dp(4), dp(3), dp(4));
    row.addView(btn, lp);
  }

  private void bindAppIcon(ImageView iv, String pkg) {
    Drawable cached = ICON_CACHE.get(pkg);
    if (cached != null) {
      iv.setImageDrawable(cached);
      return;
    }
    iv.setTag(pkg);
    executor.execute(
        () -> {
          try {
            Drawable d = getPackageManager().getApplicationIcon(pkg);
            ICON_CACHE.put(pkg, d);
            main.post(
                () -> {
                  if (pkg.equals(iv.getTag())) iv.setImageDrawable(d);
                });
          } catch (Exception ignored) {
          }
        });
  }

  private void launchApp(AppItem app) {
    long now = System.currentTimeMillis();
    SharedPreferences prefs = getSharedPreferences(PREF_USAGE, MODE_PRIVATE);
    prefs
        .edit()
        .putInt("c_" + app.pkg, app.launchCount + 1)
        .putLong("t_" + app.pkg, now)
        .apply();
    // Update in-memory cache immediately so the next open reflects this launch without rescanning.
    List<AppItem> updated = new ArrayList<>(cachedApps.size());
    for (AppItem item : cachedApps) {
      if (item.pkg.equals(app.pkg) && item.activity.equals(app.activity)) {
        updated.add(new AppItem(item.pkg, item.activity, item.label, item.launchCount + 1, now));
      } else {
        updated.add(item);
      }
    }
    sortByUsage(updated);
    cachedApps = Collections.unmodifiableList(updated);
    allApps = cachedApps;
    try {
      Intent intent = new Intent(Intent.ACTION_MAIN);
      intent.addCategory(Intent.CATEGORY_LAUNCHER);
      intent.setComponent(new ComponentName(app.pkg, app.activity));
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
      startActivity(intent);
      closeInstant();
    } catch (Exception e) {
      Intent fallback = getPackageManager().getLaunchIntentForPackage(app.pkg);
      if (fallback != null) {
        fallback.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        startActivity(fallback);
        closeInstant();
      } else {
        Toast.makeText(this, "앱을 실행할 수 없습니다.", Toast.LENGTH_SHORT).show();
      }
    }
  }

  private void openAppInfo(String pkg) {
    try {
      Intent i =
          new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg));
      i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      startActivity(i);
      closeInstant();
    } catch (Exception ignored) {
    }
  }

  private void openSettings(String action) {
    try {
      Intent i = new Intent(action);
      i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      startActivity(i);
      closeInstant();
    } catch (Exception e) {
      Toast.makeText(this, "설정 화면을 열 수 없습니다.", Toast.LENGTH_SHORT).show();
    }
  }

  private void openUrl(String url) {
    try {
      Intent i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
      i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
      startActivity(i);
      closeInstant();
    } catch (Exception e) {
      Toast.makeText(this, "브라우저 또는 앱을 열 수 없습니다.", Toast.LENGTH_SHORT).show();
    }
  }

  private static String encode(String s) {
    return Uri.encode(s);
  }

  private int dp(int n) {
    return Math.round(getResources().getDisplayMetrics().density * n);
  }

  private GradientDrawable rounded(int fill, int radiusDp) {
    GradientDrawable d = new GradientDrawable();
    d.setColor(fill);
    d.setCornerRadius(dp(radiusDp));
    return d;
  }

  private Drawable ripple(int radiusDp) {
    return new RippleDrawable(
        android.content.res.ColorStateList.valueOf(getColor(R.color.gs_outline)),
        null,
        rounded(0xFFFFFFFF, radiusDp));
  }
}
