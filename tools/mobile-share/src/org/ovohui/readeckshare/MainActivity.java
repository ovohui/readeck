// SPDX-License-Identifier: AGPL-3.0-only
package org.ovohui.readeckshare;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewConfiguration;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedCallback;
import android.window.OnBackInvokedDispatcher;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Readeck Android V1.1.4 — Mobile-first native client + Windows Explorer-style Folders.
 *
 * Key upgrades:
 * 1. Fixed /api/bookmarks/folders integration + full Windows Explorer-style folder manager
 *    (Icon Grid & Detail List modes, custom folder cover images, multi-select Add Bookmarks,
 *    long-press & "⋯" options menu for Name / Cover / Password Encryption).
 * 2. Bottom 4-tab bar stays interactive across sub-pages; tapping any tab closes overlays
 *    and switches cleanly (immersive bookmark reading hides the bar and restores on back).
 * 3. Instant 0ms global Dark / Light / System theme across all native screens AND WebViews.
 * 4. Mobile-native edge-swipe & system back navigation: swiping back while reading a bookmark
 *    returns directly to the previous native list/folder instead of getting trapped in WebView history.
 */
public class MainActivity extends Activity {
    private static final int FILE_CHOOSER_REQ = 1001;

    private static final int ACCENT_BLUE = Color.parseColor("#0A84FF");
    private static final int ACCENT_RED = Color.parseColor("#FF453A");
    private static final int ACCENT_ORANGE = Color.parseColor("#FF9F0A");
    private static final int ACCENT_GREEN = Color.parseColor("#30D158");

    private static final int TAB_HOME = 0;
    private static final int TAB_FOLDERS = 1;
    private static final int TAB_WEB = 2;
    private static final int TAB_SETTINGS = 3;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private final LruCache<String, Bitmap> coverCache = new LruCache<>(64);

    private boolean dark;
    private FrameLayout rootLayout;
    private FrameLayout contentHost;
    private LinearLayout floatingTabBar;
    private View homeView, foldersView, webViewTab, settingsView;
    private final LinearLayout[] tabItems = new LinearLayout[4];
    private final TextView[] tabIcons = new TextView[4];
    private final TextView[] tabLabels = new TextView[4];
    private int currentTab = -1;

    // Home state
    private EditText searchInput;
    private LinearLayout filterRow;
    private LinearLayout cardsContainer;
    private TextView homeStatus;
    private String currentFilter = "all";
    private String currentSearch = "";
    private JSONArray cachedHomeItems = new JSONArray();

    // Explorer Folders state
    private LinearLayout folderBreadcrumbsRow;
    private TextView folderUpBtn;
    private TextView folderViewToggleBtn;
    private LinearLayout foldersStage;
    private int currentFolderId = 0;
    private JSONArray cachedFolders = new JSONArray();
    private JSONArray cachedFolderBookmarks = new JSONArray();

    // Direct Web Tab state
    private WebView serverWeb;
    private ProgressBar serverWebProgress;

    // Reader / Sub-page overlay
    private FrameLayout readerOverlay;
    private LinearLayout readerContainerCol;
    private WebView readerWeb;
    private ProgressBar readerProgress;
    private TextView readerTitleView;
    private boolean readerIsBookmark = true;
    private String readerEntryPath = "";

    // Settings labels
    private TextView accountStatusLabel;
    private TextView cookieStatusLabel;
    private TextView themeStatusLabel;

    private ValueCallback<Uri[]> filePathCallback;
    private OnBackInvokedCallback backCallback;
    private volatile boolean polling;
    private String pendingClientId;
    private String pendingDeviceCode;
    private int pollIntervalSeconds = 5;

    // Dynamic palette helpers
    private int cBgGrouped() { return dark ? Color.parseColor("#0F1115") : Color.parseColor("#F2F2F7"); }
    private int cBgCard() { return dark ? Color.parseColor("#1A1D24") : Color.WHITE; }
    private int cBgFill() { return dark ? Color.parseColor("#252A34") : Color.parseColor("#E9E9EE"); }
    private int cLabelPrimary() { return dark ? Color.parseColor("#F2F4F8") : Color.parseColor("#1C1C1E"); }
    private int cLabelSecondary() { return dark ? Color.parseColor("#9AA1AE") : Color.parseColor("#6E6E73"); }
    private int cLabelTertiary() { return dark ? Color.parseColor("#6E7685") : Color.parseColor("#8E8E93"); }
    private int cSeparator() { return dark ? Color.parseColor("#2B303C") : Color.parseColor("#E5E5EA"); }
    private int cAccentSoft() { return dark ? Color.parseColor("#173252") : Color.parseColor("#E5F1FF"); }
    private int cTabBarBg() { return dark ? Color.argb(246, 26, 29, 36) : Color.argb(246, 255, 255, 255); }
    private int cTabBarBorder() { return dark ? Color.argb(70, 255, 255, 255) : Color.argb(28, 0, 0, 0); }

    private int dialogTheme() {
        return dark ? android.R.style.Theme_Material_Dialog_Alert
                : android.R.style.Theme_Material_Light_Dialog_Alert;
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        dark = Prefs.isDark(this);
        setupStatusBar();
        setContentView(buildRoot());
        registerSystemBackCallback();
        switchTab(TAB_HOME);
        refreshBookmarks();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if ("system".equals(Prefs.themeMode(this))) {
            boolean newDark = Prefs.isDark(this);
            if (newDark != dark) {
                applyGlobalTheme(newDark);
            }
        }
    }

    @Override
    protected void onDestroy() {
        polling = false;
        unregisterSystemBackCallback();
        if (serverWeb != null) { serverWeb.destroy(); serverWeb = null; }
        if (readerWeb != null) { readerWeb.destroy(); readerWeb = null; }
        super.onDestroy();
    }

    private void registerSystemBackCallback() {
        if (Build.VERSION.SDK_INT >= 33) {
            backCallback = this::handleAppBack;
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, backCallback);
        }
    }

    private void unregisterSystemBackCallback() {
        if (Build.VERSION.SDK_INT >= 33 && backCallback != null) {
            getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(backCallback);
            backCallback = null;
        }
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        handleAppBack();
    }

    /**
     * Mobile-first back hierarchy:
     * 1. Reader overlay open:
     *    - If reading a bookmark: swipe back returns straight to the native list/folder
     *      (unless the user clicked an external link that left the bookmark path).
     *    - If viewing a settings sub-page: step back only if navigated deeper, otherwise close overlay.
     * 2. In Folders tab inside a subfolder -> go up to parent folder.
     * 3. In Web tab with WebView history -> step WebView back; at root -> go to Home tab.
     * 4. In any non-Home tab -> switch to Home tab; in Home tab -> exit app.
     */
    private void handleAppBack() {
        if (readerOverlay != null && readerOverlay.getVisibility() == View.VISIBLE) {
            if (readerWeb != null && readerWeb.canGoBack()) {
                String curPath = extractPath(readerWeb.getUrl());
                boolean stillOnEntry = curPath.isEmpty() || "about:blank".equals(readerWeb.getUrl())
                        || curPath.equals(readerEntryPath);
                if (!readerIsBookmark && !stillOnEntry) {
                    readerWeb.goBack();
                    return;
                }
                if (readerIsBookmark && !stillOnEntry && !curPath.startsWith("/bookmarks/")) {
                    readerWeb.goBack();
                    return;
                }
            }
            closeReaderOverlay();
            return;
        }
        if (currentTab == TAB_FOLDERS && currentFolderId > 0) {
            navigateFolderUp();
            return;
        }
        if (currentTab == TAB_WEB && serverWeb != null && serverWeb.canGoBack()) {
            String p = extractPath(serverWeb.getUrl());
            if (!"/bookmarks".equals(p) && !"/".equals(p)) {
                serverWeb.goBack();
                return;
            }
        }
        if (currentTab != TAB_HOME) {
            switchTab(TAB_HOME);
            return;
        }
        finish();
    }

    private String extractPath(String url) {
        if (url == null || url.isEmpty()) return "";
        try {
            Uri u = Uri.parse(url);
            return u.getPath() == null ? "" : u.getPath();
        } catch (Exception e) {
            return "";
        }
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        if (requestCode == FILE_CHOOSER_REQ && filePathCallback != null) {
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                } else if (data.getClipData() != null) {
                    ClipData clip = data.getClipData();
                    results = new Uri[clip.getItemCount()];
                    for (int i = 0; i < clip.getItemCount(); i++) {
                        results[i] = clip.getItemAt(i).getUri();
                    }
                }
            }
            filePathCallback.onReceiveValue(results);
            filePathCallback = null;
            return;
        }
        super.onActivityResult(requestCode, resultCode, data);
    }

    @SuppressWarnings("deprecation")
    private void setupStatusBar() {
        Window w = getWindow();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            w.setStatusBarColor(cBgGrouped());
            w.setNavigationBarColor(cBgGrouped());
            int vis = w.getDecorView().getSystemUiVisibility();
            if (dark) {
                vis &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            } else {
                vis |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
            }
            w.getDecorView().setSystemUiVisibility(vis);
        }
    }

    /** Instant 0ms theme switch across all native views + live WebViews. */
    private void toggleQuickDarkTheme() {
        boolean targetDark = !dark;
        Prefs.setThemeMode(this, targetDark ? "dark" : "light");
        applyGlobalTheme(targetDark);
    }

    private void applyGlobalTheme(boolean newDark) {
        dark = newDark;
        setupStatusBar();

        boolean wasReaderOpen = readerOverlay != null && readerOverlay.getVisibility() == View.VISIBLE;
        String savedReaderTitle = readerTitleView != null ? readerTitleView.getText().toString() : "";
        String savedReaderUrl = readerWeb != null ? readerWeb.getUrl() : null;
        boolean savedIsBm = readerIsBookmark;
        int savedTab = currentTab < 0 ? TAB_HOME : currentTab;
        String savedSearch = searchInput != null ? searchInput.getText().toString() : currentSearch;
        String savedServerUrl = serverWeb != null ? serverWeb.getUrl() : null;

        if (serverWeb != null) { serverWeb.destroy(); serverWeb = null; }
        if (readerWeb != null) { readerWeb.destroy(); readerWeb = null; }

        currentTab = -1;
        setContentView(buildRoot());
        if (searchInput != null && !savedSearch.isEmpty()) {
            searchInput.setText(savedSearch);
        }
        switchTab(savedTab);
        renderBookmarkCards(Prefs.server(this), cachedHomeItems);
        if (savedTab == TAB_FOLDERS) {
            renderFolderExplorer();
        }
        if (savedServerUrl != null && serverWeb != null) {
            serverWeb.loadUrl(savedServerUrl);
        }
        if (wasReaderOpen && savedReaderUrl != null && !"about:blank".equals(savedReaderUrl)) {
            openReaderOverlay(savedReaderTitle, savedReaderUrl, savedIsBm);
        }
    }

    private void syncWebViewTheme(WebView wv) {
        if (wv == null) return;
        wv.setBackgroundColor(cBgCard());
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                wv.getSettings().setForceDark(dark ? WebSettings.FORCE_DARK_ON : WebSettings.FORCE_DARK_OFF);
            } catch (Throwable ignored) {
            }
        }
        String mode = dark ? "dark" : "light";
        String js = "(function(){try{"
                + "localStorage.setItem('theme','" + mode + "');"
                + "if(" + (dark ? "true" : "false") + "){document.documentElement.classList.add('dark');}"
                + "else{document.documentElement.classList.remove('dark');}"
                + "window.dispatchEvent(new Event('storage'));"
                + "}catch(e){}})();";
        wv.evaluateJavascript(js, null);
    }

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private GradientDrawable roundedRect(int color, int radiusDp, int strokeColor, int strokePx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(radiusDp));
        if (strokePx > 0) {
            d.setStroke(strokePx, strokeColor);
        }
        return d;
    }

    private View buildRoot() {
        rootLayout = new FrameLayout(this);
        rootLayout.setBackgroundColor(cBgGrouped());

        contentHost = new FrameLayout(this);
        rootLayout.addView(contentHost, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        homeView = buildHomeView();
        foldersView = buildFoldersView();
        webViewTab = buildWebTabView();
        settingsView = buildSettingsView();

        contentHost.addView(homeView);
        contentHost.addView(foldersView);
        contentHost.addView(webViewTab);
        contentHost.addView(settingsView);

        // Reader / Sub-page overlay added BEFORE floatingTabBar so the bottom tab bar
        // stays interactive on top when visible (and hides cleanly during full-screen article reading).
        readerOverlay = buildReaderOverlay();
        readerOverlay.setVisibility(View.GONE);
        rootLayout.addView(readerOverlay, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        floatingTabBar = buildFloatingTabBar();
        FrameLayout.LayoutParams tbParams = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        tbParams.setMargins(dp(18), 0, dp(18), dp(14));
        rootLayout.addView(floatingTabBar, tbParams);

        return rootLayout;
    }

    private LinearLayout buildFloatingTabBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setPadding(dp(6), dp(6), dp(6), dp(6));
        bar.setBackground(roundedRect(cTabBarBg(), 28, cTabBarBorder(), 1));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            bar.setElevation(dp(16));
        }

        String[] icons = {"▤", "◫", "⊕", "⚙"};
        String[] labels = {"书签", "文件夹", "网页版", "设置"};

        for (int i = 0; i < 4; i++) {
            final int idx = i;
            LinearLayout item = new LinearLayout(this);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setPadding(dp(4), dp(7), dp(4), dp(7));
            item.setClickable(true);
            item.setOnClickListener(v -> {
                v.animate().scaleX(0.92f).scaleY(0.92f).setDuration(70)
                        .withEndAction(() -> v.animate().scaleX(1f).scaleY(1f).setDuration(120).start())
                        .start();
                onTabBarClicked(idx);
            });

            TextView ic = new TextView(this);
            ic.setText(icons[i]);
            ic.setTextSize(17);
            ic.setGravity(Gravity.CENTER);

            TextView lb = new TextView(this);
            lb.setText(labels[i]);
            lb.setTextSize(11);
            lb.setGravity(Gravity.CENTER);

            item.addView(ic);
            item.addView(lb);
            tabItems[i] = item;
            tabIcons[i] = ic;
            tabLabels[i] = lb;

            bar.addView(item, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        return bar;
    }

    /** Tapping any bottom tab ALWAYS closes any open sub-page overlay and switches immediately. */
    private void onTabBarClicked(int idx) {
        boolean hadOverlay = readerOverlay != null && readerOverlay.getVisibility() == View.VISIBLE;
        if (hadOverlay) {
            closeReaderOverlayImmediate();
        }
        if (currentTab == idx) {
            // Tapping active tab resets it to root (e.g. root folder or /bookmarks web home)
            if (idx == TAB_FOLDERS && currentFolderId > 0) {
                currentFolderId = 0;
                refreshFolders();
            } else if (idx == TAB_WEB && serverWeb != null) {
                serverWeb.loadUrl(Prefs.server(this) + "/bookmarks");
            }
            return;
        }
        switchTab(idx);
    }

    private void switchTab(int idx) {
        currentTab = idx;
        View[] views = {homeView, foldersView, webViewTab, settingsView};
        for (int i = 0; i < views.length; i++) {
            View v = views[i];
            if (i == idx) {
                v.setVisibility(View.VISIBLE);
                v.setAlpha(0f);
                v.setTranslationY(dp(8));
                v.animate().alpha(1f).translationY(0f).setDuration(180).start();
            } else {
                v.setVisibility(View.GONE);
            }
        }

        for (int i = 0; i < 4; i++) {
            boolean active = i == idx;
            tabItems[i].setBackground(active ? roundedRect(cAccentSoft(), 22, 0, 0) : null);
            tabIcons[i].setTextColor(active ? ACCENT_BLUE : cLabelTertiary());
            tabLabels[i].setTextColor(active ? ACCENT_BLUE : cLabelTertiary());
            tabLabels[i].setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        }

        if (idx == TAB_FOLDERS) {
            refreshFolders();
        } else if (idx == TAB_WEB && serverWeb != null) {
            if (serverWeb.getUrl() == null) {
                serverWeb.loadUrl(Prefs.server(this) + "/bookmarks");
            } else {
                syncWebViewTheme(serverWeb);
            }
        } else if (idx == TAB_SETTINGS) {
            updateSettingsLabels();
        }
    }

    // -------------------------------------------------------------------------
    // Tab 0: Native Home (Bookmarks Feed)
    // -------------------------------------------------------------------------
    private View buildHomeView() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(cBgGrouped());

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(20), dp(14), dp(16), dp(8));

        TextView title = new TextView(this);
        title.setText("书签");
        title.setTextSize(28);
        title.setTextColor(cLabelPrimary());
        title.setTypeface(null, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView themeBtn = makeCircleButton(dark ? "☀" : "☾", cBgCard(), cLabelPrimary());
        themeBtn.setOnClickListener(v -> toggleQuickDarkTheme());
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        tLp.rightMargin = dp(8);
        header.addView(themeBtn, tLp);

        TextView refreshBtn = makeCircleButton("↻", cBgCard(), cLabelPrimary());
        refreshBtn.setOnClickListener(v -> refreshBookmarks());
        LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        rLp.rightMargin = dp(8);
        header.addView(refreshBtn, rLp);

        TextView addBtn = makeCircleButton("+", ACCENT_BLUE, Color.WHITE);
        addBtn.setOnClickListener(v -> showAddBookmarkDialog());
        header.addView(addBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));
        page.addView(header);

        LinearLayout searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.HORIZONTAL);
        searchWrap.setGravity(Gravity.CENTER_VERTICAL);
        searchWrap.setPadding(dp(14), 0, dp(10), 0);
        searchWrap.setBackground(roundedRect(cBgFill(), 14, 0, 0));

        searchInput = new EditText(this);
        searchInput.setHint("搜索标题、来源或内容");
        searchInput.setHintTextColor(cLabelTertiary());
        searchInput.setTextColor(cLabelPrimary());
        searchInput.setTextSize(15);
        searchInput.setBackground(null);
        searchInput.setSingleLine(true);
        searchInput.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        searchInput.setOnEditorActionListener((v, actionId, event) -> {
            currentSearch = searchInput.getText().toString().trim();
            refreshBookmarks();
            return true;
        });
        searchWrap.addView(searchInput, new LinearLayout.LayoutParams(0, dp(40), 1f));

        TextView doSearch = new TextView(this);
        doSearch.setText("搜索");
        doSearch.setTextSize(13);
        doSearch.setTextColor(ACCENT_BLUE);
        doSearch.setTypeface(null, Typeface.BOLD);
        doSearch.setPadding(dp(8), dp(6), dp(4), dp(6));
        doSearch.setOnClickListener(v -> {
            currentSearch = searchInput.getText().toString().trim();
            refreshBookmarks();
        });
        searchWrap.addView(doSearch);

        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        swLp.setMargins(dp(16), 0, dp(16), dp(10));
        page.addView(searchWrap, swLp);

        HorizontalScrollView hsv = new HorizontalScrollView(this);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setPadding(dp(16), 0, dp(16), dp(10));
        filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        hsv.addView(filterRow);
        page.addView(hsv);
        renderFilterPills();

        ScrollView scroll = new ScrollView(this);
        cardsContainer = new LinearLayout(this);
        cardsContainer.setOrientation(LinearLayout.VERTICAL);
        cardsContainer.setPadding(dp(16), dp(2), dp(16), dp(100));

        homeStatus = new TextView(this);
        homeStatus.setTextSize(14);
        homeStatus.setTextColor(cLabelSecondary());
        homeStatus.setGravity(Gravity.CENTER);
        homeStatus.setPadding(dp(16), dp(28), dp(16), dp(28));
        cardsContainer.addView(homeStatus);

        scroll.addView(cardsContainer);
        page.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return page;
    }

    private TextView makeCircleButton(String symbol, int bg, int fg) {
        TextView b = new TextView(this);
        b.setText(symbol);
        b.setTextSize(18);
        b.setTextColor(fg);
        b.setGravity(Gravity.CENTER);
        b.setTypeface(null, Typeface.BOLD);
        boolean bordered = bg == cBgCard();
        b.setBackground(roundedRect(bg, 18, bordered ? cSeparator() : 0, bordered ? 1 : 0));
        return b;
    }

    private void renderFilterPills() {
        filterRow.removeAllViews();
        String[][] defs = {
                {"all", "全部"},
                {"unread", "未读"},
                {"favorites", "收藏"},
                {"archives", "归档"},
                {"article", "文章"},
                {"video", "视频"},
                {"photo", "图片"},
        };
        for (String[] def : defs) {
            final String key = def[0];
            boolean active = key.equals(currentFilter);
            TextView pill = new TextView(this);
            pill.setText(def[1]);
            pill.setTextSize(13);
            pill.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
            pill.setTextColor(active ? Color.WHITE : cLabelPrimary());
            pill.setPadding(dp(14), dp(7), dp(14), dp(7));
            pill.setBackground(roundedRect(active ? ACCENT_BLUE : cBgCard(), 18,
                    active ? 0 : cSeparator(), active ? 0 : 1));
            pill.setOnClickListener(v -> {
                currentFilter = key;
                renderFilterPills();
                refreshBookmarks();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp.rightMargin = dp(8);
            filterRow.addView(pill, lp);
        }
    }

    private void refreshBookmarks() {
        String token = Prefs.token(this);
        String base = Prefs.server(this);
        if (token.isEmpty()) {
            cardsContainer.removeAllViews();
            cardsContainer.addView(buildEmptyCard(
                    "尚未登录 Readeck",
                    "请前往底部「设置」Tab 使用设备码登录或填入 API Token。",
                    "去设置", () -> switchTab(TAB_SETTINGS)));
            return;
        }
        cardsContainer.removeAllViews();
        homeStatus.setText("正在加载书签…");
        cardsContainer.addView(homeStatus);

        new Thread(() -> {
            try {
                JSONArray items = Api.listBookmarks(base, token, currentFilter, currentSearch, 50);
                cachedHomeItems = items;
                ui.post(() -> renderBookmarkCards(base, items));
            } catch (Exception e) {
                ui.post(() -> {
                    cardsContainer.removeAllViews();
                    cardsContainer.addView(buildEmptyCard("加载失败", e.getMessage(), "重试", this::refreshBookmarks));
                });
            }
        }).start();
    }

    private void renderBookmarkCards(String base, JSONArray items) {
        if (cardsContainer == null) return;
        cardsContainer.removeAllViews();
        if (items == null || items.length() == 0) {
            cardsContainer.addView(buildEmptyCard(
                    "这里还是空的",
                    "点击右上角「+」粘贴链接，或从其他 App 分享到 Readeck（后台静默保存）。",
                    "添加书签", this::showAddBookmarkDialog));
            return;
        }
        for (int i = 0; i < items.length(); i++) {
            JSONObject bm = items.optJSONObject(i);
            if (bm == null) continue;
            cardsContainer.addView(buildBookmarkCard(base, bm, 0));
        }
    }

    private View buildEmptyCard(String title, String desc, String actionText, Runnable action) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setGravity(Gravity.CENTER);
        card.setPadding(dp(24), dp(26), dp(24), dp(26));
        card.setBackground(roundedRect(cBgCard(), 18, cSeparator(), 1));

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(17);
        t.setTypeface(null, Typeface.BOLD);
        t.setTextColor(cLabelPrimary());
        t.setGravity(Gravity.CENTER);
        card.addView(t);

        TextView d = new TextView(this);
        d.setText(desc);
        d.setTextSize(13);
        d.setTextColor(cLabelSecondary());
        d.setGravity(Gravity.CENTER);
        d.setPadding(0, dp(8), 0, dp(16));
        card.addView(d);

        if (actionText != null && action != null) {
            Button btn = new Button(this);
            btn.setText(actionText);
            btn.setTextColor(Color.WHITE);
            btn.setAllCaps(false);
            btn.setBackground(roundedRect(ACCENT_BLUE, 14, 0, 0));
            btn.setPadding(dp(20), dp(8), dp(20), dp(8));
            btn.setOnClickListener(v -> action.run());
            card.addView(btn);
        }

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(16);
        card.setLayoutParams(lp);
        return card;
    }

    private String extractThumb(JSONObject bm) {
        JSONObject res = bm.optJSONObject("resources");
        if (res != null) {
            JSONObject thumb = res.optJSONObject("thumbnail");
            if (thumb == null) thumb = res.optJSONObject("image");
            if (thumb != null) return thumb.optString("src", "");
        }
        return "";
    }

    private View buildBookmarkCard(String base, JSONObject bm, int insideFolderId) {
        final String uid = bm.optString("id", "");
        final String title = bm.optString("title", "无标题");
        final String site = bm.optString("site_name", bm.optString("site", ""));
        final String type = bm.optString("type", "article");
        final boolean isMarked = bm.optBoolean("is_marked", false);
        final boolean isArchived = bm.optBoolean("is_archived", false);
        final int readTime = bm.optInt("reading_time", 0);
        final String thumbUrl = extractThumb(bm);

        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(14), dp(14), dp(14), dp(10));
        card.setBackground(roundedRect(cBgCard(), 18, cSeparator(), 1));

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.TOP);

        if (!thumbUrl.isEmpty()) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setBackground(roundedRect(cBgFill(), 12, 0, 0));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                iv.setClipToOutline(true);
            }
            LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(dp(80), dp(80));
            ivLp.rightMargin = dp(12);
            top.addView(iv, ivLp);
            loadCoverAsync(iv, thumbUrl);
        }

        LinearLayout metaCol = new LinearLayout(this);
        metaCol.setOrientation(LinearLayout.VERTICAL);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextSize(15);
        tvTitle.setLineSpacing(dp(2), 1f);
        tvTitle.setMaxLines(2);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        tvTitle.setTextColor(cLabelPrimary());
        tvTitle.setTypeface(null, Typeface.BOLD);
        metaCol.addView(tvTitle);

        String sub = site;
        if (readTime > 0) sub += " · " + readTime + " 分钟";
        if ("video".equals(type)) sub += " · 视频";
        else if ("photo".equals(type)) sub += " · 图集";

        TextView tvSub = new TextView(this);
        tvSub.setText(sub);
        tvSub.setTextSize(12);
        tvSub.setTextColor(cLabelSecondary());
        tvSub.setPadding(0, dp(4), 0, dp(5));
        metaCol.addView(tvSub);

        JSONArray labels = bm.optJSONArray("labels");
        if (labels != null && labels.length() > 0) {
            TextView tagView = new TextView(this);
            tagView.setText(labels.optString(0));
            tagView.setTextSize(11);
            tagView.setTextColor(cLabelSecondary());
            tagView.setPadding(dp(8), dp(2), dp(8), dp(2));
            tagView.setBackground(roundedRect(cBgGrouped(), 8, cSeparator(), 1));
            metaCol.addView(tagView, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        }

        top.addView(metaCol, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card.addView(top);

        View div = new View(this);
        div.setBackgroundColor(cSeparator());
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        dLp.setMargins(0, dp(10), 0, dp(6));
        card.addView(div, dLp);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setGravity(Gravity.CENTER_VERTICAL);

        TextView favBtn = makeActionText(isMarked ? "♥ 收藏" : "♡ 收藏", isMarked ? ACCENT_ORANGE : cLabelSecondary());
        favBtn.setOnClickListener(v -> toggleBookmarkFlag(uid, "is_marked", !isMarked));
        actions.addView(favBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView moveBtn = makeActionText("◫ 文件夹", ACCENT_BLUE);
        moveBtn.setOnClickListener(v -> showMoveBookmarkSheet(uid, title, thumbUrl, insideFolderId));
        actions.addView(moveBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView refetchBtn = makeActionText("↻ 重抓", ACCENT_BLUE);
        refetchBtn.setOnClickListener(v -> refetchBookmark(uid));
        actions.addView(refetchBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView archBtn = makeActionText(isArchived ? "已归档" : "归档", isArchived ? ACCENT_GREEN : cLabelSecondary());
        archBtn.setOnClickListener(v -> toggleBookmarkFlag(uid, "is_archived", !isArchived));
        actions.addView(archBtn, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 0.85f));

        TextView delBtn = makeActionText("删除", ACCENT_RED);
        delBtn.setOnClickListener(v -> confirmDeleteBookmark(uid, title));
        actions.addView(delBtn, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        card.addView(actions);
        card.setOnClickListener(v -> openReaderOverlay(title, base + "/bookmarks/" + uid, true));
        card.setOnLongClickListener(v -> {
            showMoveBookmarkSheet(uid, title, thumbUrl, insideFolderId);
            return true;
        });

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(12);
        card.setLayoutParams(lp);
        return card;
    }

    private void showMoveBookmarkSheet(String uid, String bmTitle, String thumbUrl, int insideFolderId) {
        String base = Prefs.server(this);
        String token = Prefs.token(this);
        new Thread(() -> {
            try {
                JSONArray list = Api.listFolders(base, token);
                cachedFolders = list;
                ui.post(() -> {
                    List<String> labels = new ArrayList<>();
                    List<Runnable> runs = new ArrayList<>();

                    if (insideFolderId > 0 && !thumbUrl.isEmpty()) {
                        labels.add("设为当前文件夹显示封面");
                        runs.add(() -> updateFolderCoverQuick(insideFolderId, thumbUrl));
                    }
                    if (insideFolderId > 0) {
                        labels.add("从当前文件夹移出（移回根目录）");
                        runs.add(() -> moveSingleBookmark(0, uid));
                    }
                    for (int i = 0; i < list.length(); i++) {
                        JSONObject f = list.optJSONObject(i);
                        if (f == null) continue;
                        final int fid = f.optInt("id");
                        final String fname = f.optString("name", "未命名");
                        boolean locked = f.optBoolean("is_locked", false);
                        boolean unlocked = f.optBoolean("is_unlocked", !locked);
                        if (fid == insideFolderId || (locked && !unlocked)) continue;
                        labels.add("移动到文件夹：" + fname);
                        runs.add(() -> moveSingleBookmark(fid, uid));
                    }
                    if (labels.isEmpty()) {
                        Toast.makeText(this, "请先在「文件夹」页新建文件夹", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    new AlertDialog.Builder(this, dialogTheme())
                            .setTitle(bmTitle)
                            .setItems(labels.toArray(new String[0]), (d, which) -> runs.get(which).run())
                            .setNegativeButton("取消", null)
                            .show();
                });
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "获取文件夹失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private void moveSingleBookmark(int targetFolderId, String uid) {
        new Thread(() -> {
            try {
                List<String> ids = new ArrayList<>();
                ids.add(uid);
                Api.assignBookmarksToFolder(Prefs.server(this), Prefs.token(this), targetFolderId, ids);
                ui.post(() -> {
                    Toast.makeText(this, targetFolderId == 0 ? "已移回根目录" : "已添加到文件夹", Toast.LENGTH_SHORT).show();
                    if (currentTab == TAB_FOLDERS) refreshFolders();
                    else refreshBookmarks();
                });
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "移动失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void updateFolderCoverQuick(int folderId, String coverUrl) {
        new Thread(() -> {
            try {
                Api.updateFolder(Prefs.server(this), Prefs.token(this), folderId, null, coverUrl, "", "");
                ui.post(() -> {
                    Toast.makeText(this, "已更新文件夹封面", Toast.LENGTH_SHORT).show();
                    refreshFolders();
                });
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "设置封面失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void refetchBookmark(String uid) {
        String base = Prefs.server(this);
        String token = Prefs.token(this);
        Toast.makeText(this, "已发起重新抓取…", Toast.LENGTH_SHORT).show();
        new Thread(() -> {
            try {
                Api.refetchBookmark(base, token, uid);
                ui.post(() -> Toast.makeText(this, "已加入重抓队列，稍后刷新查看", Toast.LENGTH_SHORT).show());
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "重抓失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private TextView makeActionText(String label, int color) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextSize(12);
        tv.setTextColor(color);
        tv.setPadding(dp(3), dp(4), dp(3), dp(4));
        return tv;
    }

    private void loadCoverAsync(ImageView iv, String url) {
        if (url == null || url.isEmpty()) return;
        String fullUrl = url.startsWith("http") ? url : Prefs.server(this) + (url.startsWith("/") ? "" : "/") + url;
        Bitmap cached = coverCache.get(fullUrl);
        if (cached != null) {
            iv.setImageBitmap(cached);
            return;
        }
        iv.setTag(fullUrl);
        new Thread(() -> {
            try {
                HttpURLConnection conn = (HttpURLConnection) new URL(fullUrl).openConnection();
                conn.setConnectTimeout(8000);
                conn.setReadTimeout(8000);
                String tok = Prefs.token(this);
                if (!tok.isEmpty() && fullUrl.startsWith(Prefs.server(this))) {
                    conn.setRequestProperty("Authorization", "Bearer " + tok);
                }
                try (InputStream in = conn.getInputStream()) {
                    Bitmap bmp = BitmapFactory.decodeStream(in);
                    if (bmp != null) {
                        coverCache.put(fullUrl, bmp);
                        ui.post(() -> {
                            if (fullUrl.equals(iv.getTag())) iv.setImageBitmap(bmp);
                        });
                    }
                } finally {
                    conn.disconnect();
                }
            } catch (Exception ignored) {
            }
        }).start();
    }

    private void toggleBookmarkFlag(String uid, String field, boolean value) {
        String base = Prefs.server(this);
        String token = Prefs.token(this);
        new Thread(() -> {
            try {
                JSONObject patch = new JSONObject();
                patch.put(field, value);
                Api.updateBookmark(base, token, uid, patch);
                ui.post(() -> {
                    if (currentTab == TAB_FOLDERS) refreshFolders();
                    else refreshBookmarks();
                });
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "操作失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private void confirmDeleteBookmark(String uid, String title) {
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("删除书签")
                .setMessage("确定要删除「" + title + "」吗？（会同步删除归档的图片与视频）")
                .setPositiveButton("删除", (d, w) -> {
                    String base = Prefs.server(this);
                    String token = Prefs.token(this);
                    new Thread(() -> {
                        try {
                            Api.deleteBookmark(base, token, uid);
                            ui.post(() -> {
                                if (currentTab == TAB_FOLDERS) refreshFolders();
                                else refreshBookmarks();
                            });
                        } catch (Exception e) {
                            ui.post(() -> Toast.makeText(this, "删除失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
                        }
                    }).start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showAddBookmarkDialog() {
        String clip = readClipboardText();
        String prefill = Api.extractFirstUrl(clip);
        if (prefill.isEmpty()) prefill = clip;

        EditText input = makeStyledEditText("粘贴链接或小红书 / 酷安 / B站分享文案", prefill, false);
        input.setMinLines(2);
        input.setMaxLines(4);

        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(dp(18), dp(10), dp(18), dp(4));
        wrap.addView(input, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("添加书签")
                .setView(wrap)
                .setPositiveButton("保存", (d, w) -> {
                    String raw = input.getText().toString().trim();
                    String url = Api.extractFirstUrl(raw);
                    if (url.isEmpty()) url = raw;
                    if (!url.startsWith("http://") && !url.startsWith("https://")) {
                        Toast.makeText(this, "未检测到有效链接", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    final String targetUrl = url;
                    String base = Prefs.server(this);
                    String token = Prefs.token(this);
                    Toast.makeText(this, "正在保存…", Toast.LENGTH_SHORT).show();
                    new Thread(() -> {
                        try {
                            Api.createBookmark(base, token, targetUrl, "", "");
                            ui.post(() -> {
                                Toast.makeText(this, "已保存到 Readeck", Toast.LENGTH_SHORT).show();
                                refreshBookmarks();
                            });
                        } catch (Exception e) {
                            ui.post(() -> Toast.makeText(this, "保存失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
                        }
                    }).start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private EditText makeStyledEditText(String hint, String text, boolean password) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(cLabelTertiary());
        et.setTextColor(cLabelPrimary());
        if (text != null) et.setText(text);
        et.setTextSize(14);
        et.setPadding(dp(12), dp(10), dp(12), dp(10));
        et.setBackground(roundedRect(cBgFill(), 10, cSeparator(), 1));
        if (password) {
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        return et;
    }

    private String readClipboardText() {
        ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        if (cm == null || !cm.hasPrimaryClip()) return "";
        ClipData cd = cm.getPrimaryClip();
        if (cd == null || cd.getItemCount() == 0) return "";
        CharSequence cs = cd.getItemAt(0).coerceToText(this);
        return cs == null ? "" : cs.toString().trim();
    }

    // -------------------------------------------------------------------------
    // Tab 1: Windows Explorer-Style Native Folder Manager
    // -------------------------------------------------------------------------
    private View buildFoldersView() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(cBgGrouped());

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(20), dp(14), dp(16), dp(6));

        TextView title = new TextView(this);
        title.setText("文件夹");
        title.setTextSize(28);
        title.setTextColor(cLabelPrimary());
        title.setTypeface(null, Typeface.BOLD);
        header.addView(title, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        folderViewToggleBtn = makePillButton("detail".equals(Prefs.folderViewMode(this)) ? "▤ 图标" : "☰ 详细", cBgCard(), cLabelPrimary());
        folderViewToggleBtn.setOnClickListener(v -> {
            String next = "detail".equals(Prefs.folderViewMode(this)) ? "grid" : "detail";
            Prefs.setFolderViewMode(this, next);
            folderViewToggleBtn.setText("detail".equals(next) ? "▤ 图标" : "☰ 详细");
            renderFolderExplorer();
        });
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        vLp.rightMargin = dp(8);
        header.addView(folderViewToggleBtn, vLp);

        TextView addBmBtn = makePillButton("+ 添书签", cBgCard(), ACCENT_BLUE);
        addBmBtn.setOnClickListener(v -> openAddBookmarksPickerForCurrent());
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        abLp.rightMargin = dp(8);
        header.addView(addBmBtn, abLp);

        TextView newFolderBtn = makeCircleButton("+", ACCENT_BLUE, Color.WHITE);
        newFolderBtn.setOnClickListener(v -> showFolderEditDialog(null, currentFolderId));
        header.addView(newFolderBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));
        page.addView(header);

        // Explorer address / breadcrumb bar
        LinearLayout navBar = new LinearLayout(this);
        navBar.setOrientation(LinearLayout.HORIZONTAL);
        navBar.setGravity(Gravity.CENTER_VERTICAL);
        navBar.setPadding(dp(16), dp(4), dp(16), dp(8));

        folderUpBtn = makePillButton("↑ 上级", cBgCard(), cLabelPrimary());
        folderUpBtn.setOnClickListener(v -> navigateFolderUp());
        LinearLayout.LayoutParams upLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(32));
        upLp.rightMargin = dp(8);
        navBar.addView(folderUpBtn, upLp);

        HorizontalScrollView crumbScroll = new HorizontalScrollView(this);
        crumbScroll.setHorizontalScrollBarEnabled(false);
        crumbScroll.setBackground(roundedRect(cBgCard(), 10, cSeparator(), 1));
        crumbScroll.setPadding(dp(10), dp(5), dp(10), dp(5));
        folderBreadcrumbsRow = new LinearLayout(this);
        folderBreadcrumbsRow.setOrientation(LinearLayout.HORIZONTAL);
        folderBreadcrumbsRow.setGravity(Gravity.CENTER_VERTICAL);
        crumbScroll.addView(folderBreadcrumbsRow);
        navBar.addView(crumbScroll, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        page.addView(navBar);

        TextView hint = new TextView(this);
        hint.setText("点击打开文件夹；长按或点右上角「⋯」可编辑封面、名称与加密隐藏。");
        hint.setTextSize(11);
        hint.setTextColor(cLabelSecondary());
        hint.setPadding(dp(20), 0, dp(20), dp(8));
        page.addView(hint);

        ScrollView scroll = new ScrollView(this);
        foldersStage = new LinearLayout(this);
        foldersStage.setOrientation(LinearLayout.VERTICAL);
        foldersStage.setPadding(dp(16), dp(2), dp(16), dp(104));
        scroll.addView(foldersStage);
        page.addView(scroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return page;
    }

    private TextView makePillButton(String text, int bg, int fg) {
        TextView b = new TextView(this);
        b.setText(text);
        b.setTextSize(12);
        b.setTextColor(fg);
        b.setTypeface(null, Typeface.BOLD);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(11), dp(4), dp(11), dp(4));
        b.setBackground(roundedRect(bg, 16, cSeparator(), 1));
        return b;
    }

    private JSONObject findFolderById(int id) {
        if (cachedFolders == null) return null;
        for (int i = 0; i < cachedFolders.length(); i++) {
            JSONObject f = cachedFolders.optJSONObject(i);
            if (f != null && f.optInt("id") == id) return f;
        }
        return null;
    }

    private void navigateFolderUp() {
        if (currentFolderId <= 0) return;
        JSONObject cur = findFolderById(currentFolderId);
        currentFolderId = (cur != null && !cur.isNull("parent_id")) ? cur.optInt("parent_id", 0) : 0;
        refreshFolders();
    }

    private void refreshFolders() {
        String token = Prefs.token(this);
        String base = Prefs.server(this);
        if (token.isEmpty()) {
            foldersStage.removeAllViews();
            foldersStage.addView(buildEmptyCard("尚未登录", "请先在「设置」中登录后管理文件夹。", "去设置", () -> switchTab(TAB_SETTINGS)));
            return;
        }
        foldersStage.removeAllViews();
        TextView loading = new TextView(this);
        loading.setText("正在加载文件夹…");
        loading.setTextColor(cLabelSecondary());
        loading.setGravity(Gravity.CENTER);
        loading.setPadding(dp(16), dp(28), dp(16), dp(28));
        foldersStage.addView(loading);

        final int targetId = currentFolderId;
        new Thread(() -> {
            try {
                JSONArray fList = Api.listFolders(base, token);
                cachedFolders = fList;
                JSONArray bList = Api.listBookmarksByFolder(base, token, targetId, 80);
                cachedFolderBookmarks = bList;
                ui.post(this::renderFolderExplorer);
            } catch (Exception e) {
                ui.post(() -> {
                    foldersStage.removeAllViews();
                    foldersStage.addView(buildEmptyCard("加载失败", e.getMessage(), "重试", this::refreshFolders));
                });
            }
        }).start();
    }

    private void renderFolderBreadcrumbs() {
        if (folderBreadcrumbsRow == null) return;
        folderBreadcrumbsRow.removeAllViews();
        folderUpBtn.setAlpha(currentFolderId == 0 ? 0.45f : 1f);
        folderUpBtn.setEnabled(currentFolderId > 0);

        List<int[]> ids = new ArrayList<>();
        List<String> names = new ArrayList<>();
        ids.add(new int[]{0});
        names.add("根目录");

        if (currentFolderId > 0) {
            List<JSONObject> stack = new ArrayList<>();
            JSONObject cur = findFolderById(currentFolderId);
            int guard = 0;
            while (cur != null && guard++ < 20) {
                stack.add(0, cur);
                int pid = cur.isNull("parent_id") ? 0 : cur.optInt("parent_id", 0);
                cur = pid > 0 ? findFolderById(pid) : null;
            }
            for (JSONObject s : stack) {
                ids.add(new int[]{s.optInt("id")});
                names.add(s.optString("name", "文件夹"));
            }
        }

        for (int i = 0; i < names.size(); i++) {
            if (i > 0) {
                TextView sep = new TextView(this);
                sep.setText(" › ");
                sep.setTextSize(13);
                sep.setTextColor(cLabelTertiary());
                folderBreadcrumbsRow.addView(sep);
            }
            final int fid = ids.get(i)[0];
            boolean isLast = i == names.size() - 1;
            TextView crumb = new TextView(this);
            crumb.setText(names.get(i));
            crumb.setTextSize(13);
            crumb.setTextColor(isLast ? cLabelPrimary() : ACCENT_BLUE);
            crumb.setTypeface(null, isLast ? Typeface.BOLD : Typeface.NORMAL);
            crumb.setOnClickListener(v -> {
                if (fid != currentFolderId) {
                    currentFolderId = fid;
                    refreshFolders();
                }
            });
            folderBreadcrumbsRow.addView(crumb);
        }
    }

    private List<JSONObject> currentChildFolders() {
        List<JSONObject> out = new ArrayList<>();
        if (cachedFolders == null) return out;
        for (int i = 0; i < cachedFolders.length(); i++) {
            JSONObject f = cachedFolders.optJSONObject(i);
            if (f == null) continue;
            int pid = f.isNull("parent_id") ? 0 : f.optInt("parent_id", 0);
            if (pid == currentFolderId) out.add(f);
        }
        return out;
    }

    private void renderFolderExplorer() {
        if (foldersStage == null) return;
        renderFolderBreadcrumbs();
        foldersStage.removeAllViews();

        List<JSONObject> subFolders = currentChildFolders();
        int bmCount = cachedFolderBookmarks == null ? 0 : cachedFolderBookmarks.length();

        if (subFolders.isEmpty() && bmCount == 0) {
            if (currentFolderId == 0) {
                foldersStage.addView(buildEmptyCard("暂无文件夹", "点击右上角「+」创建文件夹，再将想要的书签添加进来。", "新建文件夹", () -> showFolderEditDialog(null, 0)));
            } else {
                foldersStage.addView(buildEmptyCard("此文件夹为空", "点击上方「+ 添书签」勾选书签添加进来，或新建子文件夹。", "添加书签", this::openAddBookmarksPickerForCurrent));
            }
            return;
        }

        boolean detailMode = "detail".equals(Prefs.folderViewMode(this));
        if (detailMode) {
            if (!subFolders.isEmpty()) {
                LinearLayout group = makeGroupedCard();
                for (int i = 0; i < subFolders.size(); i++) {
                    if (i > 0) addDivider(group);
                    group.addView(buildFolderDetailRow(subFolders.get(i)));
                }
                foldersStage.addView(group);
            }
        } else {
            // 2-column Windows Explorer icon/cover grid
            for (int i = 0; i < subFolders.size(); i += 2) {
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.HORIZONTAL);
                LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                rLp.bottomMargin = dp(10);
                row.setLayoutParams(rLp);

                View left = buildFolderGridTile(subFolders.get(i));
                LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                lLp.rightMargin = dp(5);
                row.addView(left, lLp);

                if (i + 1 < subFolders.size()) {
                    View right = buildFolderGridTile(subFolders.get(i + 1));
                    LinearLayout.LayoutParams rgLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    rgLp.leftMargin = dp(5);
                    row.addView(right, rgLp);
                } else {
                    View spacer = new View(this);
                    LinearLayout.LayoutParams spLp = new LinearLayout.LayoutParams(0, 1, 1f);
                    spLp.leftMargin = dp(5);
                    row.addView(spacer, spLp);
                }
                foldersStage.addView(row);
            }
        }

        if (bmCount > 0) {
            TextView sec = makeSectionLabel(currentFolderId == 0 ? "根目录未归档书签 (" + bmCount + ")" : "此文件夹内的书签 (" + bmCount + ")");
            foldersStage.addView(sec);
            String base = Prefs.server(this);
            if (detailMode) {
                LinearLayout bmGroup = makeGroupedCard();
                for (int i = 0; i < bmCount; i++) {
                    JSONObject bm = cachedFolderBookmarks.optJSONObject(i);
                    if (bm == null) continue;
                    if (i > 0) addDivider(bmGroup);
                    bmGroup.addView(buildBookmarkDetailRow(base, bm));
                }
                foldersStage.addView(bmGroup);
            } else {
                for (int i = 0; i < bmCount; i++) {
                    JSONObject bm = cachedFolderBookmarks.optJSONObject(i);
                    if (bm == null) continue;
                    foldersStage.addView(buildBookmarkCard(base, bm, currentFolderId));
                }
            }
        }
    }

    private View buildFolderGridTile(JSONObject f) {
        final int id = f.optInt("id");
        final String name = f.optString("name", "未命名");
        final String coverUrl = f.optString("cover_url", "");
        final boolean isLocked = f.optBoolean("is_locked", false);
        final boolean isUnlocked = f.optBoolean("is_unlocked", !isLocked);
        final int count = f.optInt("bookmark_count", 0);
        final int subCount = f.optInt("subfolder_count", 0);

        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(LinearLayout.VERTICAL);
        tile.setBackground(roundedRect(cBgCard(), 16, cSeparator(), 1));
        tile.setPadding(dp(10), dp(10), dp(10), dp(12));

        FrameLayout preview = new FrameLayout(this);
        preview.setBackground(roundedRect(cBgFill(), 12, 0, 0));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            preview.setClipToOutline(true);
        }

        if (!coverUrl.isEmpty() && (!isLocked || isUnlocked)) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            preview.addView(iv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            loadCoverAsync(iv, coverUrl);
        } else {
            TextView glyph = new TextView(this);
            glyph.setText(isLocked ? (isUnlocked ? "◫ 解锁" : "◫ 加密") : "◫");
            glyph.setTextSize(isLocked ? 16 : 30);
            glyph.setTypeface(null, Typeface.BOLD);
            glyph.setTextColor(isLocked ? (isUnlocked ? ACCENT_GREEN : ACCENT_ORANGE) : ACCENT_ORANGE);
            glyph.setGravity(Gravity.CENTER);
            preview.addView(glyph, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        }

        TextView moreBtn = new TextView(this);
        moreBtn.setText("⋯");
        moreBtn.setTextSize(15);
        moreBtn.setTextColor(Color.WHITE);
        moreBtn.setGravity(Gravity.CENTER);
        moreBtn.setBackground(roundedRect(Color.argb(150, 15, 23, 42), 14, 0, 0));
        moreBtn.setOnClickListener(v -> showFolderActionsSheet(f));
        FrameLayout.LayoutParams mLp = new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.TOP | Gravity.END);
        mLp.setMargins(dp(6), dp(6), dp(6), dp(6));
        preview.addView(moreBtn, mLp);

        tile.addView(preview, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(96)));

        TextView tvName = new TextView(this);
        tvName.setText(name);
        tvName.setTextSize(15);
        tvName.setTypeface(null, Typeface.BOLD);
        tvName.setTextColor(cLabelPrimary());
        tvName.setMaxLines(1);
        tvName.setEllipsize(TextUtils.TruncateAt.END);
        tvName.setPadding(dp(2), dp(8), dp(2), dp(2));
        tile.addView(tvName);

        TextView tvSub = new TextView(this);
        if (isLocked && !isUnlocked) {
            tvSub.setText("已加密隐藏 · 点击解锁");
            tvSub.setTextColor(ACCENT_ORANGE);
        } else {
            String s = (subCount > 0 ? subCount + " 子目录 · " : "") + count + " 篇书签";
            tvSub.setText(s);
            tvSub.setTextColor(cLabelSecondary());
        }
        tvSub.setTextSize(11);
        tvSub.setPadding(dp(2), 0, dp(2), 0);
        tile.addView(tvSub);

        tile.setOnClickListener(v -> onFolderClicked(id, name, isLocked, isUnlocked));
        tile.setOnLongClickListener(v -> {
            showFolderActionsSheet(f);
            return true;
        });
        return tile;
    }

    private View buildFolderDetailRow(JSONObject f) {
        final int id = f.optInt("id");
        final String name = f.optString("name", "未命名");
        final String coverUrl = f.optString("cover_url", "");
        final boolean isLocked = f.optBoolean("is_locked", false);
        final boolean isUnlocked = f.optBoolean("is_unlocked", !isLocked);
        final int count = f.optInt("bookmark_count", 0);
        final int subCount = f.optInt("subfolder_count", 0);
        final String updated = f.optString("updated", "");

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(12), dp(10), dp(12));

        if (!coverUrl.isEmpty() && (!isLocked || isUnlocked)) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setBackground(roundedRect(cBgFill(), 8, 0, 0));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) iv.setClipToOutline(true);
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(40), dp(40));
            iLp.rightMargin = dp(12);
            row.addView(iv, iLp);
            loadCoverAsync(iv, coverUrl);
        } else {
            TextView icon = new TextView(this);
            icon.setText(isLocked ? (isUnlocked ? "解" : "锁") : "◫");
            icon.setTextSize(15);
            icon.setTypeface(null, Typeface.BOLD);
            icon.setTextColor(isLocked ? (isUnlocked ? ACCENT_GREEN : ACCENT_ORANGE) : ACCENT_ORANGE);
            icon.setGravity(Gravity.CENTER);
            icon.setBackground(roundedRect(cBgFill(), 10, cSeparator(), 1));
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(40), dp(40));
            iLp.rightMargin = dp(12);
            row.addView(icon, iLp);
        }

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        TextView tvName = new TextView(this);
        tvName.setText(name);
        tvName.setTextSize(15);
        tvName.setTextColor(cLabelPrimary());
        tvName.setTypeface(null, Typeface.BOLD);
        col.addView(tvName);

        TextView tvInfo = new TextView(this);
        String datePart = updated.length() >= 10 ? updated.substring(0, 10) : "";
        if (isLocked && !isUnlocked) {
            tvInfo.setText("加密隐藏 · 点击输入密码解锁");
            tvInfo.setTextColor(ACCENT_ORANGE);
        } else {
            tvInfo.setText("文件夹 · " + (subCount > 0 ? subCount + " 子目录 · " : "") + count + " 篇书签"
                    + (datePart.isEmpty() ? "" : " · " + datePart));
            tvInfo.setTextColor(cLabelSecondary());
        }
        tvInfo.setTextSize(11);
        tvInfo.setPadding(0, dp(2), 0, 0);
        col.addView(tvInfo);
        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView more = new TextView(this);
        more.setText("⋯");
        more.setTextSize(18);
        more.setTextColor(cLabelSecondary());
        more.setPadding(dp(10), dp(4), dp(10), dp(4));
        more.setOnClickListener(v -> showFolderActionsSheet(f));
        row.addView(more);

        row.setOnClickListener(v -> onFolderClicked(id, name, isLocked, isUnlocked));
        row.setOnLongClickListener(v -> {
            showFolderActionsSheet(f);
            return true;
        });
        return row;
    }

    private View buildBookmarkDetailRow(String base, JSONObject bm) {
        final String uid = bm.optString("id", "");
        final String title = bm.optString("title", "无标题");
        final String site = bm.optString("site_name", bm.optString("site", "书签"));
        final String created = bm.optString("created", "");
        final String thumbUrl = extractThumb(bm);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(10), dp(10), dp(10));

        if (!thumbUrl.isEmpty()) {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            iv.setBackground(roundedRect(cBgFill(), 8, 0, 0));
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) iv.setClipToOutline(true);
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(dp(40), dp(40));
            iLp.rightMargin = dp(12);
            row.addView(iv, iLp);
            loadCoverAsync(iv, thumbUrl);
        }

        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(title);
        tvTitle.setTextSize(14);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setTextColor(cLabelPrimary());
        tvTitle.setMaxLines(1);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(tvTitle);

        TextView tvSub = new TextView(this);
        String d = created.length() >= 10 ? created.substring(0, 10) : "";
        tvSub.setText(site + (d.isEmpty() ? "" : " · " + d));
        tvSub.setTextSize(11);
        tvSub.setTextColor(cLabelSecondary());
        col.addView(tvSub);

        row.addView(col, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView more = new TextView(this);
        more.setText("⋯");
        more.setTextSize(18);
        more.setTextColor(cLabelSecondary());
        more.setPadding(dp(10), dp(4), dp(10), dp(4));
        more.setOnClickListener(v -> showMoveBookmarkSheet(uid, title, thumbUrl, currentFolderId));
        row.addView(more);

        row.setOnClickListener(v -> openReaderOverlay(title, base + "/bookmarks/" + uid, true));
        row.setOnLongClickListener(v -> {
            showMoveBookmarkSheet(uid, title, thumbUrl, currentFolderId);
            return true;
        });
        return row;
    }

    private void onFolderClicked(int id, String name, boolean isLocked, boolean isUnlocked) {
        if (isLocked && !isUnlocked) {
            showFolderUnlockDialog(id, name, true);
        } else {
            currentFolderId = id;
            refreshFolders();
        }
    }

    private void showFolderActionsSheet(JSONObject f) {
        final int id = f.optInt("id");
        final String name = f.optString("name", "未命名");
        final boolean isLocked = f.optBoolean("is_locked", false);
        final boolean isUnlocked = f.optBoolean("is_unlocked", !isLocked);

        List<String> opts = new ArrayList<>();
        List<Runnable> actions = new ArrayList<>();

        if (isLocked && !isUnlocked) {
            opts.add("输入密码解锁");
            actions.add(() -> showFolderUnlockDialog(id, name, true));
        } else {
            opts.add("打开文件夹");
            actions.add(() -> {
                currentFolderId = id;
                refreshFolders();
            });
            opts.add("编辑与设置（封面 / 名称 / 加密隐藏）");
            actions.add(() -> showFolderEditDialog(f, 0));
            opts.add("添加书签到此文件夹…");
            actions.add(() -> showAddBookmarksToFolderDialog(id, name));
            opts.add("在此新建子文件夹…");
            actions.add(() -> showFolderEditDialog(null, id));
            if (isLocked && isUnlocked) {
                opts.add("立即重新锁定隐藏");
                actions.add(() -> runFolderPasswordAction(id, "relock", "", false));
            }
            opts.add("删除文件夹");
            actions.add(() -> confirmDeleteFolder(id, name));
        }

        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(name)
                .setItems(opts.toArray(new String[0]), (d, which) -> actions.get(which).run())
                .setNegativeButton("取消", null)
                .show();
    }

    /** Unified Create / Edit dialog supporting Name, Cover URL (plus 1-tap bookmark cover picker), and Encryption. */
    private void showFolderEditDialog(JSONObject existing, int parentId) {
        final boolean isEdit = existing != null;
        final int folderId = isEdit ? existing.optInt("id") : 0;
        final boolean wasLocked = isEdit && existing.optBoolean("is_locked", false);

        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(6));

        box.addView(makeFieldLabel("文件夹名称"));
        EditText nameEt = makeStyledEditText("例如：技术精选 / 私密图集",
                isEdit ? existing.optString("name", "") : "", false);
        box.addView(nameEt);

        box.addView(makeFieldLabel("显示封面图片 URL（留空显示默认文件夹图标）"));
        EditText coverEt = makeStyledEditText("https://... 或点击下方选用书签封面",
                isEdit ? existing.optString("cover_url", "") : "", false);
        box.addView(coverEt);

        LinearLayout coverPickRow = new LinearLayout(this);
        coverPickRow.setOrientation(LinearLayout.HORIZONTAL);
        coverPickRow.setPadding(0, dp(6), 0, dp(2));
        TextView clearCoverBtn = makePillButton("清除封面", cBgCard(), cLabelSecondary());
        clearCoverBtn.setOnClickListener(v -> coverEt.setText(""));
        coverPickRow.addView(clearCoverBtn);

        if (isEdit) {
            TextView pickFromBmBtn = makePillButton("从文件夹内书签选封面", cBgCard(), ACCENT_BLUE);
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            pLp.leftMargin = dp(8);
            coverPickRow.addView(pickFromBmBtn, pLp);
            pickFromBmBtn.setOnClickListener(v -> pickCoverFromFolderBookmarks(folderId, coverEt));
        }
        box.addView(coverPickRow);

        box.addView(makeFieldLabel(wasLocked ? "加密隐藏设置（当前：已开启加密隐藏）" : "加密隐藏设置（开启后在全部/未读书签中彻底隐藏）"));
        String[] lockLabels = wasLocked
                ? new String[]{"保持当前加密状态", "保存后立即重新锁定并隐藏", "修改加密密码", "取消加密隐藏（恢复公开）"}
                : new String[]{"不开启加密（公开文件夹）", "开启加密并全站隐藏"};
        String[] lockCodes = wasLocked
                ? new String[]{"", "relock", "lock", "clear"}
                : new String[]{"", "lock"};

        Spinner lockSpinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_dropdown_item, lockLabels);
        lockSpinner.setAdapter(adapter);
        box.addView(lockSpinner);

        EditText pwEt = makeStyledEditText(wasLocked ? "修改密码填新密码；取消加密填原密码" : "设置至少 4 位加密密码", "", true);
        LinearLayout.LayoutParams pwLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pwLp.topMargin = dp(8);
        box.addView(pwEt, pwLp);

        sv.addView(box);

        new AlertDialog.Builder(this, dialogTheme())
                .setTitle(isEdit ? "设置文件夹「" + existing.optString("name") + "」" : (parentId > 0 ? "新建子文件夹" : "新建文件夹"))
                .setView(sv)
                .setPositiveButton("保存", (d, w) -> {
                    String newName = nameEt.getText().toString().trim();
                    if (newName.isEmpty()) {
                        Toast.makeText(this, "请输入文件夹名称", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    String newCover = coverEt.getText().toString().trim();
                    String lockCode = lockCodes[lockSpinner.getSelectedItemPosition()];
                    String pw = pwEt.getText().toString().trim();

                    new Thread(() -> {
                        try {
                            String base = Prefs.server(this);
                            String tok = Prefs.token(this);
                            if (!isEdit) {
                                Api.createFolderFull(base, tok, newName, parentId, newCover, "lock".equals(lockCode) ? pw : "");
                            } else {
                                Api.updateFolder(base, tok, folderId, newName, newCover, lockCode, pw);
                            }
                            ui.post(() -> {
                                Toast.makeText(this, isEdit ? "文件夹已更新" : "文件夹已创建", Toast.LENGTH_SHORT).show();
                                refreshFolders();
                            });
                        } catch (Exception e) {
                            ui.post(() -> Toast.makeText(this, "保存失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
                        }
                    }).start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void pickCoverFromFolderBookmarks(int folderId, EditText targetInput) {
        new Thread(() -> {
            try {
                JSONArray list = Api.listBookmarksByFolder(Prefs.server(this), Prefs.token(this), folderId, 30);
                List<String> titles = new ArrayList<>();
                List<String> urls = new ArrayList<>();
                for (int i = 0; i < list.length(); i++) {
                    JSONObject bm = list.optJSONObject(i);
                    if (bm == null) continue;
                    String u = extractThumb(bm);
                    if (!u.isEmpty()) {
                        titles.add(bm.optString("title", "书签 " + (i + 1)));
                        urls.add(u);
                    }
                }
                ui.post(() -> {
                    if (urls.isEmpty()) {
                        Toast.makeText(this, "该文件夹内暂无带封面图的书签", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    new AlertDialog.Builder(this, dialogTheme())
                            .setTitle("选择一篇书签的封面")
                            .setItems(titles.toArray(new String[0]), (d, which) -> targetInput.setText(urls.get(which)))
                            .setNegativeButton("取消", null)
                            .show();
                });
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "读取书签失败：" + e.getMessage(), Toast.LENGTH_SHORT).show());
            }
        }).start();
    }

    private TextView makeFieldLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(cLabelSecondary());
        tv.setPadding(dp(2), dp(10), dp(2), dp(4));
        return tv;
    }

    private void openAddBookmarksPickerForCurrent() {
        if (currentFolderId > 0) {
            JSONObject cur = findFolderById(currentFolderId);
            showAddBookmarksToFolderDialog(currentFolderId, cur != null ? cur.optString("name", "当前文件夹") : "当前文件夹");
            return;
        }
        List<JSONObject> subs = currentChildFolders();
        List<String> names = new ArrayList<>();
        List<Integer> ids = new ArrayList<>();
        for (JSONObject f : subs) {
            boolean locked = f.optBoolean("is_locked", false);
            boolean unlocked = f.optBoolean("is_unlocked", !locked);
            if (!locked || unlocked) {
                names.add(f.optString("name", "未命名"));
                ids.add(f.optInt("id"));
            }
        }
        if (ids.isEmpty()) {
            Toast.makeText(this, "请先新建或解锁一个文件夹", Toast.LENGTH_SHORT).show();
            return;
        }
        if (ids.size() == 1) {
            showAddBookmarksToFolderDialog(ids.get(0), names.get(0));
            return;
        }
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("选择要添加书签的目标文件夹")
                .setItems(names.toArray(new String[0]), (d, which) -> showAddBookmarksToFolderDialog(ids.get(which), names.get(which)))
                .setNegativeButton("取消", null)
                .show();
    }

    private void showAddBookmarksToFolderDialog(int folderId, String folderName) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(10), dp(16), dp(4));

        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        EditText searchEt = makeStyledEditText("搜索书签标题…", "", false);
        searchEt.setSingleLine(true);
        searchRow.addView(searchEt, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView findBtn = makePillButton("搜索", cBgCard(), ACCENT_BLUE);
        LinearLayout.LayoutParams fbLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(38));
        fbLp.leftMargin = dp(8);
        searchRow.addView(findBtn, fbLp);
        box.addView(searchRow);

        ScrollView sv = new ScrollView(this);
        LinearLayout listCol = new LinearLayout(this);
        listCol.setOrientation(LinearLayout.VERTICAL);
        listCol.setPadding(0, dp(8), 0, dp(8));
        sv.addView(listCol);
        LinearLayout.LayoutParams svLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(320));
        svLp.topMargin = dp(6);
        box.addView(sv, svLp);

        final Set<String> selected = new HashSet<>();
        Runnable loader = () -> {
            String q = searchEt.getText().toString().trim();
            listCol.removeAllViews();
            TextView tip = new TextView(this);
            tip.setText("正在加载书签…");
            tip.setTextColor(cLabelSecondary());
            tip.setPadding(dp(6), dp(12), dp(6), dp(12));
            listCol.addView(tip);
            new Thread(() -> {
                try {
                    JSONArray arr = Api.listBookmarks(Prefs.server(this), Prefs.token(this), "all", q, 60);
                    ui.post(() -> {
                        listCol.removeAllViews();
                        if (arr.length() == 0) {
                            TextView empty = new TextView(this);
                            empty.setText("没有找到匹配书签");
                            empty.setTextColor(cLabelSecondary());
                            empty.setPadding(dp(6), dp(12), dp(6), dp(12));
                            listCol.addView(empty);
                            return;
                        }
                        for (int i = 0; i < arr.length(); i++) {
                            JSONObject bm = arr.optJSONObject(i);
                            if (bm == null) continue;
                            final String uid = bm.optString("id");
                            CheckBox cb = new CheckBox(this);
                            cb.setText(bm.optString("title", uid));
                            cb.setTextColor(cLabelPrimary());
                            cb.setTextSize(13);
                            cb.setMaxLines(2);
                            cb.setEllipsize(TextUtils.TruncateAt.END);
                            cb.setChecked(selected.contains(uid));
                            cb.setOnCheckedChangeListener((buttonView, isChecked) -> {
                                if (isChecked) selected.add(uid);
                                else selected.remove(uid);
                            });
                            listCol.addView(cb);
                        }
                    });
                } catch (Exception e) {
                    ui.post(() -> {
                        listCol.removeAllViews();
                        TextView err = new TextView(this);
                        err.setText("加载失败：" + e.getMessage());
                        err.setTextColor(ACCENT_RED);
                        listCol.addView(err);
                    });
                }
            }).start();
        };

        findBtn.setOnClickListener(v -> loader.run());
        loader.run();

        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("添加书签到「" + folderName + "」")
                .setView(box)
                .setPositiveButton("添加所选", (d, w) -> {
                    if (selected.isEmpty()) return;
                    new Thread(() -> {
                        try {
                            Api.assignBookmarksToFolder(Prefs.server(this), Prefs.token(this), folderId, new ArrayList<>(selected));
                            ui.post(() -> {
                                Toast.makeText(this, "已添加 " + selected.size() + " 篇书签", Toast.LENGTH_SHORT).show();
                                refreshFolders();
                            });
                        } catch (Exception e) {
                            ui.post(() -> Toast.makeText(this, "添加失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
                        }
                    }).start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showFolderUnlockDialog(int id, String name, boolean enterAfter) {
        EditText et = makeStyledEditText("请输入文件夹密码", "", true);
        LinearLayout wrap = new LinearLayout(this);
        wrap.setPadding(dp(20), dp(12), dp(20), dp(4));
        wrap.addView(et, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("解锁「" + name + "」")
                .setView(wrap)
                .setPositiveButton("解锁", (d, w) -> runFolderPasswordAction(id, "unlock", et.getText().toString(), enterAfter))
                .setNegativeButton("取消", null)
                .show();
    }

    private void runFolderPasswordAction(int id, String action, String password, boolean enterAfter) {
        new Thread(() -> {
            try {
                Api.folderPasswordAction(Prefs.server(this), Prefs.token(this), id, action, password);
                ui.post(() -> {
                    String tip = "unlock".equals(action) ? "已解锁" : "已重新锁定隐藏";
                    Toast.makeText(this, tip, Toast.LENGTH_SHORT).show();
                    if (enterAfter && "unlock".equals(action)) {
                        currentFolderId = id;
                    } else if ("relock".equals(action) && currentFolderId == id) {
                        currentFolderId = 0;
                    }
                    refreshFolders();
                });
            } catch (Exception e) {
                ui.post(() -> Toast.makeText(this, "操作失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
            }
        }).start();
    }

    private void confirmDeleteFolder(int id, String name) {
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("删除文件夹")
                .setMessage("确定删除「" + name + "」吗？里面的书签不会被删除，会自动移回根目录。")
                .setPositiveButton("删除", (d, w) -> new Thread(() -> {
                    try {
                        Api.deleteFolder(Prefs.server(this), Prefs.token(this), id);
                        ui.post(() -> {
                            if (currentFolderId == id) currentFolderId = 0;
                            refreshFolders();
                        });
                    } catch (Exception e) {
                        ui.post(() -> Toast.makeText(this, "删除失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
                    }
                }).start())
                .setNegativeButton("取消", null)
                .show();
    }

    // -------------------------------------------------------------------------
    // Tab 2: Direct Server Web Paste Page
    // -------------------------------------------------------------------------
    private View buildWebTabView() {
        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setBackgroundColor(cBgCard());

        serverWebProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        serverWebProgress.setMax(100);
        serverWebProgress.setVisibility(View.GONE);
        page.addView(serverWebProgress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        serverWeb = createConfiguredWebView(serverWebProgress, null);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        wLp.bottomMargin = dp(84);
        page.addView(serverWeb, wLp);

        return page;
    }

    // -------------------------------------------------------------------------
    // Tab 3: Settings (Global Dark Mode + Server + Advanced Settings)
    // -------------------------------------------------------------------------
    private View buildSettingsView() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(cBgGrouped());

        LinearLayout page = new LinearLayout(this);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(dp(16), dp(14), dp(16), dp(104));

        TextView title = new TextView(this);
        title.setText("设置");
        title.setTextSize(28);
        title.setTextColor(cLabelPrimary());
        title.setTypeface(null, Typeface.BOLD);
        title.setPadding(dp(4), 0, dp(4), dp(10));
        page.addView(title);

        page.addView(makeSectionLabel("外观与夜间模式（全局秒切）"));
        LinearLayout themeGroup = makeGroupedCard();
        themeStatusLabel = addSettingRow(themeGroup, "全局主题模式", currentThemeDesc(), v -> showThemePickerDialog());
        page.addView(themeGroup);

        page.addView(makeSectionLabel("服务器与账号"));
        LinearLayout accountGroup = makeGroupedCard();
        accountStatusLabel = addSettingRow(accountGroup, "登录状态", "点击配置服务器或登录", v -> showAuthDialog());
        addDivider(accountGroup);
        addSettingRow(accountGroup, "使用设备码登录", "推荐，自动获取 API Token", v -> showAuthDialog());
        page.addView(accountGroup);

        page.addView(makeSectionLabel("站点与系统设置"));
        LinearLayout manageGroup = makeGroupedCard();
        addSettingRow(manageGroup, "分享汇总管理", "查看、设置访问码或取消已分享链接",
                v -> openReaderOverlay("分享管理", Prefs.server(this) + "/bookmarks/shares", false));
        addDivider(manageGroup);
        addSettingRow(manageGroup, "网站整理适配器", "导入热重载 .js 适配器或下载 AI 模板",
                v -> openReaderOverlay("网站适配器", Prefs.server(this) + "/bookmarks/adapters", false));
        addDivider(manageGroup);
        addSettingRow(manageGroup, "空间清理与补抓封面", "一键清理孤儿文件与批量补抓缺失封面",
                v -> openReaderOverlay("空间清理", Prefs.server(this) + "/bookmarks/storage", false));
        addDivider(manageGroup);
        addSettingRow(manageGroup, "域名与直链设置", "统一更改图片、视频与分享直链域名",
                v -> openReaderOverlay("域名设置", Prefs.server(this) + "/bookmarks/settings/domain", false));
        addDivider(manageGroup);
        addSettingRow(manageGroup, "系统状态与帮助", "查看服务端版本、CPU、内存与存储信息",
                v -> openReaderOverlay("系统状态", Prefs.server(this) + "/docs/", false));
        page.addView(manageGroup);

        page.addView(makeSectionLabel("Cookie 与同步"));
        LinearLayout syncGroup = makeGroupedCard();
        cookieStatusLabel = addSettingRow(syncGroup, "同步服务端 Site Cookies", "拉取服务器 Cookie 到内置浏览器", v -> {
            Toast.makeText(this, "正在同步…", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                try {
                    int n = Api.syncSiteCookies(this, Prefs.server(this), Prefs.token(this));
                    ui.post(() -> {
                        Toast.makeText(this, "已同步 " + n + " 个站点的 Cookie", Toast.LENGTH_SHORT).show();
                        updateSettingsLabels();
                    });
                } catch (Exception e) {
                    ui.post(() -> Toast.makeText(this, "同步失败：" + e.getMessage(), Toast.LENGTH_LONG).show());
                }
            }).start();
        });
        page.addView(syncGroup);

        page.addView(makeSectionLabel("关于"));
        LinearLayout aboutGroup = makeGroupedCard();
        addSettingRow(aboutGroup, "版本", "Readeck Android " + Prefs.APP_VERSION, null);
        page.addView(aboutGroup);

        scroll.addView(page);
        updateSettingsLabels();
        return scroll;
    }

    private String currentThemeDesc() {
        String m = Prefs.themeMode(this);
        if ("dark".equals(m)) return "当前：黑夜模式（全局 + 阅读页）";
        if ("light".equals(m)) return "当前：白天模式（全局 + 阅读页）";
        return "当前：跟随手机系统（" + (dark ? "黑夜" : "白天") + "）";
    }

    private void showThemePickerDialog() {
        String[] labels = {"跟随手机系统", "白天模式（全局）", "黑夜模式（全局）"};
        String[] codes = {"system", "light", "dark"};
        String cur = Prefs.themeMode(this);
        int checked = "light".equals(cur) ? 1 : ("dark".equals(cur) ? 2 : 0);
        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("全局主题模式")
                .setSingleChoiceItems(labels, checked, (d, which) -> {
                    d.dismiss();
                    Prefs.setThemeMode(this, codes[which]);
                    boolean targetDark = Prefs.isDark(this);
                    if (targetDark != dark) {
                        applyGlobalTheme(targetDark);
                    } else {
                        updateSettingsLabels();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private TextView makeSectionLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextSize(12);
        tv.setTextColor(cLabelSecondary());
        tv.setPadding(dp(12), dp(14), dp(12), dp(6));
        return tv;
    }

    private LinearLayout makeGroupedCard() {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(roundedRect(cBgCard(), 16, cSeparator(), 1));
        return card;
    }

    private TextView addSettingRow(LinearLayout group, String title, String subtitle, View.OnClickListener click) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(16), dp(13), dp(16), dp(13));
        if (click != null) row.setOnClickListener(click);

        LinearLayout left = new LinearLayout(this);
        left.setOrientation(LinearLayout.VERTICAL);

        TextView t = new TextView(this);
        t.setText(title);
        t.setTextSize(15);
        t.setTextColor(cLabelPrimary());
        left.addView(t);

        TextView sub = new TextView(this);
        sub.setText(subtitle);
        sub.setTextSize(12);
        sub.setTextColor(cLabelSecondary());
        sub.setPadding(0, dp(2), 0, 0);
        left.addView(sub);

        row.addView(left, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        if (click != null) {
            TextView chevron = new TextView(this);
            chevron.setText("›");
            chevron.setTextSize(20);
            chevron.setTextColor(cLabelTertiary());
            row.addView(chevron);
        }
        group.addView(row);
        return sub;
    }

    private void addDivider(LinearLayout group) {
        View d = new View(this);
        d.setBackgroundColor(cSeparator());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        lp.leftMargin = dp(16);
        group.addView(d, lp);
    }

    private void updateSettingsLabels() {
        if (themeStatusLabel != null) {
            themeStatusLabel.setText(currentThemeDesc());
        }
        if (accountStatusLabel != null) {
            String tok = Prefs.token(this);
            accountStatusLabel.setText(Prefs.server(this) + (tok.isEmpty() ? "（未登录）" : "（已登录）"));
        }
        if (cookieStatusLabel != null) {
            long ms = Prefs.lastCookieSyncMs(this);
            if (ms > 0) {
                String ts = new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(ms));
                cookieStatusLabel.setText("上次同步：" + ts);
            } else {
                cookieStatusLabel.setText("拉取服务器 Cookie 到内置浏览器");
            }
        }
    }

    private void showAuthDialog() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(8));

        box.addView(makeFieldLabel("服务器地址"));
        EditText serverEt = makeStyledEditText("https://...", Prefs.server(this), false);
        box.addView(serverEt);

        box.addView(makeFieldLabel("API Token（可选，或点击下方设备码登录）"));
        EditText tokenEt = makeStyledEditText("API Token", Prefs.token(this), true);
        box.addView(tokenEt);

        TextView codeTv = new TextView(this);
        codeTv.setTextSize(13);
        codeTv.setTextColor(ACCENT_BLUE);
        codeTv.setPadding(0, dp(8), 0, dp(6));
        box.addView(codeTv);

        Button devBtn = new Button(this);
        devBtn.setText("发起设备码登录");
        devBtn.setAllCaps(false);
        devBtn.setTextColor(Color.WHITE);
        devBtn.setBackground(roundedRect(ACCENT_BLUE, 12, 0, 0));
        devBtn.setOnClickListener(v -> startDeviceLogin(serverEt.getText().toString().trim(), codeTv));
        box.addView(devBtn);

        sv.addView(box);

        new AlertDialog.Builder(this, dialogTheme())
                .setTitle("服务器与登录")
                .setView(sv)
                .setPositiveButton("保存", (d, w) -> {
                    Prefs.setServer(this, serverEt.getText().toString().trim());
                    Prefs.setToken(this, tokenEt.getText().toString().trim());
                    updateSettingsLabels();
                    refreshBookmarks();
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void startDeviceLogin(String baseRaw, TextView codeTv) {
        String base = Api.normalize(baseRaw);
        Prefs.setServer(this, base);
        codeTv.setText("正在连接服务器…");
        new Thread(() -> {
            try {
                pendingClientId = Api.registerClient(base);
                JSONObject dev = Api.startDevice(base, pendingClientId);
                pendingDeviceCode = dev.getString("device_code");
                String userCode = dev.optString("user_code", "");
                String verifyUrl = dev.optString("verification_uri_complete", dev.optString("verification_uri", base));
                pollIntervalSeconds = Math.max(2, dev.optInt("interval", 5));
                polling = true;
                ui.post(() -> {
                    codeTv.setText("授权码：" + userCode + "（请在浏览器确认）");
                    if (!verifyUrl.isEmpty()) {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(verifyUrl)));
                    }
                });
                while (polling) {
                    Thread.sleep(pollIntervalSeconds * 1000L);
                    String tok = Api.pollDevice(base, pendingClientId, pendingDeviceCode);
                    if (tok != null && !tok.isEmpty()) {
                        polling = false;
                        Prefs.setToken(this, tok);
                        ui.post(() -> {
                            codeTv.setText("登录成功！");
                            updateSettingsLabels();
                            refreshBookmarks();
                        });
                        break;
                    }
                }
            } catch (Exception e) {
                polling = false;
                ui.post(() -> codeTv.setText("登录失败：" + e.getMessage()));
            }
        }).start();
    }

    // -------------------------------------------------------------------------
    // Shared Reader Overlay (Edge-Swipe Back + Instant Dark Theme + Tab Awareness)
    // -------------------------------------------------------------------------
    private FrameLayout buildReaderOverlay() {
        final int edgePx = dp(28);
        final int touchSlop = ViewConfiguration.get(this).getScaledTouchSlop();

        FrameLayout overlay = new FrameLayout(this) {
            private float downX, downY;
            private boolean swipingEdge;

            @Override
            public boolean onInterceptTouchEvent(MotionEvent ev) {
                switch (ev.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        downX = ev.getX();
                        downY = ev.getY();
                        swipingEdge = downX <= edgePx;
                        break;
                    case MotionEvent.ACTION_MOVE:
                        if (swipingEdge) {
                            float dx = ev.getX() - downX;
                            float dy = Math.abs(ev.getY() - downY);
                            if (dx > touchSlop * 1.5f && dx > dy * 1.3f) {
                                return true;
                            }
                        }
                        break;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        swipingEdge = false;
                        break;
                }
                return super.onInterceptTouchEvent(ev);
            }

            @Override
            public boolean onTouchEvent(MotionEvent ev) {
                if (swipingEdge) {
                    switch (ev.getActionMasked()) {
                        case MotionEvent.ACTION_MOVE:
                            float dx = Math.max(0f, ev.getX() - downX);
                            setTranslationX(dx * 0.85f);
                            return true;
                        case MotionEvent.ACTION_UP:
                        case MotionEvent.ACTION_CANCEL:
                            float totalDx = ev.getX() - downX;
                            swipingEdge = false;
                            if (totalDx > getWidth() * 0.22f) {
                                closeReaderOverlay();
                            } else {
                                animate().translationX(0f).setDuration(140).start();
                            }
                            return true;
                    }
                }
                return super.onTouchEvent(ev);
            }
        };
        overlay.setBackgroundColor(cBgCard());

        readerContainerCol = new LinearLayout(this);
        readerContainerCol.setOrientation(LinearLayout.VERTICAL);

        LinearLayout nav = new LinearLayout(this);
        nav.setOrientation(LinearLayout.HORIZONTAL);
        nav.setGravity(Gravity.CENTER_VERTICAL);
        nav.setPadding(dp(12), dp(10), dp(12), dp(10));
        nav.setBackgroundColor(cBgCard());

        TextView back = new TextView(this);
        back.setText("‹ 返回");
        back.setTextSize(16);
        back.setTextColor(ACCENT_BLUE);
        back.setTypeface(null, Typeface.BOLD);
        back.setPadding(dp(4), dp(4), dp(12), dp(4));
        back.setOnClickListener(v -> closeReaderOverlay());
        nav.addView(back);

        readerTitleView = new TextView(this);
        readerTitleView.setTextSize(15);
        readerTitleView.setTypeface(null, Typeface.BOLD);
        readerTitleView.setTextColor(cLabelPrimary());
        readerTitleView.setMaxLines(1);
        readerTitleView.setEllipsize(TextUtils.TruncateAt.END);
        nav.addView(readerTitleView, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView quickTheme = new TextView(this);
        quickTheme.setText(dark ? "☀" : "☾");
        quickTheme.setTextSize(17);
        quickTheme.setTextColor(cLabelPrimary());
        quickTheme.setPadding(dp(10), dp(4), dp(6), dp(4));
        quickTheme.setOnClickListener(v -> toggleQuickDarkTheme());
        nav.addView(quickTheme);

        readerContainerCol.addView(nav);

        View sep = new View(this);
        sep.setBackgroundColor(cSeparator());
        readerContainerCol.addView(sep, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        readerProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        readerProgress.setMax(100);
        readerProgress.setVisibility(View.GONE);
        readerContainerCol.addView(readerProgress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        readerWeb = createConfiguredWebView(readerProgress, null);
        readerContainerCol.addView(readerWeb, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        overlay.addView(readerContainerCol, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        return overlay;
    }

    private void openReaderOverlay(String title, String url, boolean isBookmark) {
        readerIsBookmark = isBookmark;
        readerEntryPath = extractPath(url);
        readerTitleView.setText(title);
        readerOverlay.setTranslationX(0f);

        // Full-screen immersive reading for bookmarks; keep bottom tab bar accessible on sub-pages!
        FrameLayout.LayoutParams colLp = (FrameLayout.LayoutParams) readerContainerCol.getLayoutParams();
        if (isBookmark) {
            colLp.bottomMargin = 0;
            if (floatingTabBar != null) floatingTabBar.setVisibility(View.GONE);
        } else {
            colLp.bottomMargin = dp(84);
            if (floatingTabBar != null) floatingTabBar.setVisibility(View.VISIBLE);
        }
        readerContainerCol.setLayoutParams(colLp);

        readerOverlay.setVisibility(View.VISIBLE);
        readerOverlay.setAlpha(0f);
        readerOverlay.animate().alpha(1f).setDuration(160).start();

        readerWeb.stopLoading();
        readerWeb.clearHistory();
        syncWebViewTheme(readerWeb);
        readerWeb.loadUrl(url);
    }

    private void closeReaderOverlay() {
        if (floatingTabBar != null) floatingTabBar.setVisibility(View.VISIBLE);
        readerOverlay.animate().alpha(0f).translationX(dp(40)).setDuration(140)
                .withEndAction(this::closeReaderOverlayImmediate).start();
    }

    private void closeReaderOverlayImmediate() {
        if (floatingTabBar != null) floatingTabBar.setVisibility(View.VISIBLE);
        if (readerOverlay != null) {
            readerOverlay.setVisibility(View.GONE);
            readerOverlay.setAlpha(1f);
            readerOverlay.setTranslationX(0f);
        }
        if (readerWeb != null) {
            readerWeb.stopLoading();
            readerWeb.loadUrl("about:blank");
            readerWeb.clearHistory();
        }
    }

    private interface UrlListener {
        void onUrl(String url);
    }

    private WebView createConfiguredWebView(ProgressBar progress, UrlListener urlListener) {
        WebView wv = new WebView(this);
        wv.setBackgroundColor(cBgCard());
        WebSettings s = wv.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                s.setForceDark(dark ? WebSettings.FORCE_DARK_ON : WebSettings.FORCE_DARK_OFF);
            } catch (Throwable ignored) {
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
            CookieManager.getInstance().setAcceptThirdPartyCookies(wv, true);
        }
        wv.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri u = request.getUrl();
                if (u == null) return false;
                String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase(Locale.ROOT);
                if (!scheme.equals("http") && !scheme.equals("https") && !scheme.equals("about")) {
                    return true;
                }
                return false;
            }

            @Override
            public void onPageStarted(WebView view, String url, Bitmap favicon) {
                syncWebViewTheme(view);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                syncWebViewTheme(view);
                if (view == readerWeb && url != null && extractPath(url).equals(readerEntryPath)) {
                    // Wipe any preceding about:blank entry so back gesture exits cleanly
                    view.clearHistory();
                }
                if (urlListener != null && url != null) urlListener.onUrl(url);
            }
        });
        wv.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (progress == null) return;
                progress.setProgress(newProgress);
                progress.setVisibility(newProgress < 100 ? View.VISIBLE : View.GONE);
            }

            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> callback,
                                             FileChooserParams fileChooserParams) {
                filePathCallback = callback;
                try {
                    startActivityForResult(fileChooserParams.createIntent(), FILE_CHOOSER_REQ);
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
                return true;
            }
        });
        return wv;
    }
}
