// SPDX-License-Identifier: AGPL-3.0-only
package org.ovohui.readeckshare;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

/**
 * Unified all-in-one Readeck Android client (V1.1.1):
 * - Top quick-save bar (like the web header) with Paste + Save + Clipboard auto-detect
 * - Full-featured Readeck WebView supporting folders, locked folders, AI assistant, covers, videos
 * - Built-in Settings dialog for server URL, device-code/token login, and Site Cookies sync
 */
public class MainActivity extends Activity {
    private static final int FILE_CHOOSER_REQ = 1001;

    private final Handler ui = new Handler(Looper.getMainLooper());

    private EditText quickLinkField;
    private LinearLayout clipBanner;
    private TextView clipBannerText;
    private ProgressBar loadProgress;
    private WebView mainWeb;

    private String lastClipboardUrl = "";
    private ValueCallback<Uri[]> filePathCallback;

    private volatile boolean polling;
    private String pendingClientId;
    private String pendingDeviceCode;
    private int pollIntervalSeconds = 5;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(buildUi());
        loadServerHome();
    }

    @Override
    protected void onResume() {
        super.onResume();
        ui.postDelayed(this::checkClipboardForLink, 300);
    }

    @Override
    protected void onDestroy() {
        polling = false;
        if (mainWeb != null) {
            mainWeb.destroy();
            mainWeb = null;
        }
        super.onDestroy();
    }

    @Override
    public void onBackPressed() {
        if (mainWeb != null && mainWeb.canGoBack()) {
            mainWeb.goBack();
            return;
        }
        super.onBackPressed();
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

    private int dp(int v) {
        return Math.round(getResources().getDisplayMetrics().density * v);
    }

    private View buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#FBFAF9"));

        // Top quick-save bar (matches web header save box)
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(Color.parseColor("#FFFFFF"));
        topBar.setPadding(dp(8), dp(8), dp(8), dp(8));
        topBar.setElevation(dp(2));

        quickLinkField = new EditText(this);
        quickLinkField.setSingleLine(true);
        quickLinkField.setHint("粘贴链接或分享文案保存到 Readeck…");
        quickLinkField.setTextSize(13);
        quickLinkField.setPadding(dp(10), dp(6), dp(10), dp(6));
        GradientDrawable inputBg = new GradientDrawable();
        inputBg.setColor(Color.parseColor("#F4F2F0"));
        inputBg.setCornerRadius(dp(18));
        inputBg.setStroke(dp(1), Color.parseColor("#D7CFC8"));
        quickLinkField.setBackground(inputBg);
        LinearLayout.LayoutParams fp = new LinearLayout.LayoutParams(0, dp(36), 1f);
        fp.rightMargin = dp(6);
        topBar.addView(quickLinkField, fp);

        topBar.addView(pillButton("粘贴", "#E8E4E0", "#26211D", v -> pasteAndFill()), compactParams(4));
        topBar.addView(pillButton("保存", "#0B8FAE", "#FFFFFF", v -> captureQuickLink()), compactParams(4));
        topBar.addView(pillButton("设置", "#E8E4E0", "#26211D", v -> showSettingsDialog()), compactParams(0));

        root.addView(topBar, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Clipboard auto-detect banner (for apps like Xiaoheihe / Xiaohongshu / WeChat that only copy links)
        clipBanner = new LinearLayout(this);
        clipBanner.setOrientation(LinearLayout.HORIZONTAL);
        clipBanner.setGravity(Gravity.CENTER_VERTICAL);
        clipBanner.setBackgroundColor(Color.parseColor("#E6F4F7"));
        clipBanner.setPadding(dp(10), dp(6), dp(10), dp(6));
        clipBanner.setVisibility(View.GONE);

        clipBannerText = new TextView(this);
        clipBannerText.setSingleLine(true);
        clipBannerText.setTextSize(12);
        clipBannerText.setTextColor(Color.parseColor("#064C5C"));
        clipBanner.addView(clipBannerText, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        clipBanner.addView(pillButton("一键保存", "#0B8FAE", "#FFFFFF", v -> {
            clipBanner.setVisibility(View.GONE);
            if (!lastClipboardUrl.isEmpty()) {
                launchCapture(lastClipboardUrl);
            }
        }), compactParams(4));
        clipBanner.addView(pillButton("忽略", "#D7CFC8", "#26211D", v -> clipBanner.setVisibility(View.GONE)), compactParams(0));
        root.addView(clipBanner, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        loadProgress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        loadProgress.setMax(100);
        loadProgress.setVisibility(View.GONE);
        root.addView(loadProgress, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(3)));

        // Main WebView hosting the full Readeck web app (bookmarks, folders, AI, covers, video player)
        mainWeb = new WebView(this);
        configureMainWebView();
        root.addView(mainWeb, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));

        return root;
    }

    private LinearLayout.LayoutParams compactParams(int rightMarginDp) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(34));
        lp.rightMargin = dp(rightMarginDp);
        return lp;
    }

    private Button pillButton(String label, String bgHex, String fgHex, View.OnClickListener onClick) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextSize(12);
        b.setAllCaps(false);
        b.setTextColor(Color.parseColor(fgHex));
        b.setPadding(dp(10), 0, dp(10), 0);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(bgHex));
        bg.setCornerRadius(dp(17));
        b.setBackground(bg);
        b.setOnClickListener(onClick);
        return b;
    }

    private void configureMainWebView() {
        WebSettings s = mainWeb.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setLoadsImagesAutomatically(true);
        s.setUseWideViewPort(true);
        s.setLoadWithOverviewMode(true);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_ALWAYS_ALLOW);
        s.setMediaPlaybackRequiresUserGesture(false);

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(mainWeb, true);

        mainWeb.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int newProgress) {
                if (loadProgress == null) return;
                if (newProgress >= 100) {
                    loadProgress.setVisibility(View.GONE);
                } else {
                    loadProgress.setVisibility(View.VISIBLE);
                    loadProgress.setProgress(newProgress);
                }
            }

            @Override
            public boolean onShowFileChooser(WebView webView, ValueCallback<Uri[]> callback,
                                             FileChooserParams params) {
                if (filePathCallback != null) {
                    filePathCallback.onReceiveValue(null);
                }
                filePathCallback = callback;
                try {
                    startActivityForResult(params.createIntent(), FILE_CHOOSER_REQ);
                    return true;
                } catch (Exception e) {
                    filePathCallback = null;
                    return false;
                }
            }
        });

        mainWeb.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
                Uri uri = request.getUrl();
                String host = uri.getHost() == null ? "" : uri.getHost();
                String serverHost = "";
                try {
                    serverHost = Uri.parse(Prefs.server(MainActivity.this)).getHost();
                } catch (Exception ignored) {
                }
                if (serverHost != null && !serverHost.isEmpty() && host.equalsIgnoreCase(serverHost)) {
                    return false;
                }
                // External links open in system browser so user can view original articles cleanly.
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, uri));
                    return true;
                } catch (Exception e) {
                    return false;
                }
            }
        });
    }

    private void loadServerHome() {
        String base = Prefs.server(this);
        if (mainWeb != null) {
            mainWeb.loadUrl(base + "/bookmarks");
        }
    }

    private void checkClipboardForLink() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            if (cm == null || !cm.hasPrimaryClip() || cm.getPrimaryClip() == null) return;
            CharSequence cs = cm.getPrimaryClip().getItemAt(0).coerceToText(this);
            if (cs == null) return;
            String url = ShareActivity.extractUrlFromText(cs.toString());
            if (url == null || url.isEmpty() || url.equals(lastClipboardUrl)) return;
            // Do not suggest saving our own Readeck server URL.
            if (url.startsWith(Prefs.server(this))) return;
            lastClipboardUrl = url;
            clipBannerText.setText("剪贴板链接：" + url);
            clipBanner.setVisibility(View.VISIBLE);
        } catch (Exception ignored) {
        }
    }

    private void pasteAndFill() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
            CharSequence text = cm == null || cm.getPrimaryClip() == null ? null
                    : cm.getPrimaryClip().getItemAt(0).coerceToText(this);
            if (text == null || text.length() == 0) {
                toast("剪贴板是空的");
                return;
            }
            quickLinkField.setText(text.toString().trim());
        } catch (Exception e) {
            toast("读取剪贴板失败：" + e.getMessage());
        }
    }

    private void captureQuickLink() {
        String raw = quickLinkField.getText().toString().trim();
        if (raw.isEmpty()) {
            toast("请先输入或粘贴链接");
            return;
        }
        String url = ShareActivity.extractUrlFromText(raw);
        if (url == null) {
            toast("未识别到有效 http/https 链接");
            return;
        }
        quickLinkField.setText("");
        launchCapture(url);
    }

    private void launchCapture(String url) {
        if (Prefs.token(this).isEmpty()) {
            toast("请先点右上角「设置」完成登录或填写 API 令牌");
            showSettingsDialog();
            return;
        }
        Intent i = new Intent(this, ShareActivity.class);
        i.setAction(Intent.ACTION_SEND);
        i.setType("text/plain");
        i.putExtra(Intent.EXTRA_TEXT, url);
        startActivity(i);
    }

    // ------------------------------------------------------------ Settings

    private void showSettingsDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(12));

        TextView ver = new TextView(this);
        ver.setText("Readeck 一体化客户端 " + Prefs.APP_VERSION);
        ver.setTextSize(12);
        ver.setTextColor(Color.parseColor("#6F635A"));
        box.addView(ver);

        box.addView(label("服务器地址"));
        final EditText serverInput = field(false, Prefs.server(this), Prefs.DEFAULT_SERVER);
        box.addView(serverInput);

        box.addView(label("API 令牌（用于剪藏与同步 Cookie）"));
        final EditText tokenInput = field(false, Prefs.token(this), "设备码登录后自动填入，也可粘贴 API 令牌");
        box.addView(tokenInput);

        final CheckBox desktopBox = new CheckBox(this);
        desktopBox.setText("抓取时使用桌面版 UA（更适合论坛/图文站）");
        desktopBox.setChecked(Prefs.desktopUA(this));
        box.addView(desktopBox);

        box.addView(label("页面渲染后等待毫秒数"));
        final EditText settleInput = field(true, String.valueOf(Prefs.settleMs(this)), "默认 2000");
        box.addView(settleInput);

        final TextView statusText = new TextView(this);
        statusText.setTextSize(12);
        statusText.setPadding(0, dp(8), 0, dp(4));
        box.addView(statusText);

        Button loginBtn = new Button(this);
        loginBtn.setText("用设备码登录（自动获取令牌）");
        loginBtn.setOnClickListener(v -> {
            saveFields(serverInput, tokenInput, desktopBox, settleInput);
            startDeviceLogin(tokenInput, statusText);
        });
        box.addView(loginBtn);

        Button syncCookieBtn = new Button(this);
        syncCookieBtn.setText("同步服务端站点 Cookie 到手机（小红书/知乎/贴吧等）");
        syncCookieBtn.setOnClickListener(v -> {
            saveFields(serverInput, tokenInput, desktopBox, settleInput);
            syncCookiesNow(statusText);
        });
        box.addView(syncCookieBtn);

        Button testBtn = new Button(this);
        testBtn.setText("测试连接并刷新主页");
        testBtn.setOnClickListener(v -> {
            saveFields(serverInput, tokenInput, desktopBox, settleInput);
            testConnection(statusText);
        });
        box.addView(testBtn);

        ScrollView scroll = new ScrollView(this);
        scroll.addView(box);

        new AlertDialog.Builder(this)
                .setTitle("Readeck 设置")
                .setView(scroll)
                .setPositiveButton("保存并刷新", (d, w) -> {
                    saveFields(serverInput, tokenInput, desktopBox, settleInput);
                    loadServerHome();
                    toast("设置已保存");
                })
                .setNegativeButton("关闭", null)
                .show();
    }

    private void saveFields(EditText serverInput, EditText tokenInput, CheckBox desktopBox, EditText settleInput) {
        Prefs.setServer(this, serverInput.getText().toString());
        Prefs.setToken(this, tokenInput.getText().toString());
        Prefs.setDesktopUA(this, desktopBox.isChecked());
        try {
            int ms = Integer.parseInt(settleInput.getText().toString().trim());
            Prefs.setSettleMs(this, Math.max(0, Math.min(15000, ms)));
        } catch (Exception ignored) {
        }
    }

    private TextView label(String text) {
        TextView v = new TextView(this);
        v.setText(text);
        v.setTextSize(13);
        v.setPadding(0, dp(10), 0, dp(3));
        return v;
    }

    private EditText field(boolean number, String value, String hint) {
        EditText e = new EditText(this);
        e.setSingleLine(true);
        if (number) e.setInputType(InputType.TYPE_CLASS_NUMBER);
        e.setText(value);
        e.setHint(hint);
        return e;
    }

    private void syncCookiesNow(final TextView statusText) {
        final String base = Prefs.server(this);
        final String token = Prefs.token(this);
        if (token.isEmpty()) {
            toast("请先登录或填写管理员 API 令牌");
            return;
        }
        statusText.setText("正在同步服务端 Cookie…");
        new Thread(() -> {
            try {
                int count = Api.syncSiteCookies(this, base, token);
                ui.post(() -> {
                    statusText.setText("已同步 " + count + " 个站点的 Cookie 到手机 WebView");
                    toast("同步成功：" + count + " 个站点");
                });
            } catch (Exception e) {
                ui.post(() -> statusText.setText("同步 Cookie 失败（需管理员令牌）：" + describe(e)));
            }
        }).start();
    }

    private void testConnection(final TextView statusText) {
        final String base = Prefs.server(this);
        final String token = Prefs.token(this);
        if (token.isEmpty()) {
            statusText.setText("请先填写令牌或用设备码登录");
            return;
        }
        statusText.setText("正在连接…");
        new Thread(() -> {
            try {
                JSONObject p = Api.profile(base, token);
                final String name = p.optString("user", p.optString("username", "ok"));
                ui.post(() -> {
                    statusText.setText("连接成功：" + name);
                    loadServerHome();
                });
            } catch (Exception e) {
                ui.post(() -> statusText.setText("连接失败：" + describe(e)));
            }
        }).start();
    }

    private void startDeviceLogin(final EditText tokenInput, final TextView statusText) {
        final String base = Prefs.server(this);
        polling = true;
        statusText.setText("正在申请设备码…");
        new Thread(() -> {
            try {
                final String clientId = Api.registerClient(base);
                final JSONObject dev = Api.startDevice(base, clientId);
                pendingClientId = clientId;
                pendingDeviceCode = dev.getString("device_code");
                pollIntervalSeconds = Math.max(1, dev.optInt("interval", 5));
                final String userCode = dev.getString("user_code");
                final String verify = dev.optString("verification_uri", base + "/device");
                final String verifyComplete = dev.optString("verification_uri_complete", verify);
                ui.post(() -> {
                    statusText.setText("等待授权码：" + userCode);
                    try {
                        startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(verifyComplete)));
                    } catch (Exception ignored) {
                    }
                });
                long deadline = System.currentTimeMillis() + 5 * 60 * 1000L;
                while (polling && System.currentTimeMillis() < deadline) {
                    Thread.sleep(pollIntervalSeconds * 1000L);
                    String tok = Api.pollDevice(base, pendingClientId, pendingDeviceCode);
                    if (tok != null && !tok.isEmpty()) {
                        Prefs.setToken(this, tok);
                        polling = false;
                        ui.post(() -> {
                            tokenInput.setText(tok);
                            statusText.setText("登录成功");
                            toast("设备码登录成功");
                        });
                        return;
                    }
                }
            } catch (Exception e) {
                polling = false;
                ui.post(() -> statusText.setText("登录失败：" + describe(e)));
            }
        }).start();
    }

    private static String describe(Exception e) {
        if (e instanceof Api.ApiException) {
            Api.ApiException ae = (Api.ApiException) e;
            return "HTTP " + ae.status + " " + ae.reason();
        }
        return String.valueOf(e.getMessage());
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }
}
