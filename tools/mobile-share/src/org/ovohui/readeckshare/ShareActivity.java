// SPDX-License-Identifier: AGPL-3.0-only
package org.ovohui.readeckshare;

import android.app.Activity;
import android.content.ClipData;
import android.content.Context;
import android.content.Intent;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.widget.Toast;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Instant background share receiver:
 * Extracts the URL from any incoming share intent, dispatches the upload onto
 * a background ExecutorService using application context, shows a confirmation
 * toast, and calls finish() immediately so the user stays right inside the
 * source app (Xiaohongshu / WeChat / Browser) with zero blocking overlay.
 */
public class ShareActivity extends Activity {
    private static final Pattern URL_RE =
            Pattern.compile("https?://[^\\s<>\"'（）【】《》「」\\u4e00-\\u9fa5，。、；：！？]+");

    private static final ExecutorService EXEC = Executors.newFixedThreadPool(2);
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);

        final Context appCtx = getApplicationContext();
        final String targetUrl = extractUrl(getIntent());
        final String title = extractTitle(getIntent());

        if (targetUrl == null || targetUrl.isEmpty()) {
            Toast.makeText(appCtx, "未找到有效链接", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        final String server = Prefs.server(appCtx);
        final String token = Prefs.token(appCtx);
        if (token.isEmpty()) {
            Toast.makeText(appCtx, "请先在 Readeck 设置中登录", Toast.LENGTH_LONG).show();
            Intent open = new Intent(appCtx, MainActivity.class);
            open.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(open);
            finish();
            return;
        }

        // Notify immediately and exit straight back to the calling app.
        Toast.makeText(appCtx, "已在后台保存到 Readeck…", Toast.LENGTH_SHORT).show();
        finish();
        overridePendingTransition(0, 0);

        EXEC.execute(() -> {
            try {
                Api.createBookmark(server, token, targetUrl, title, "");
                MAIN.post(() -> Toast.makeText(appCtx, "已保存到 Readeck", Toast.LENGTH_SHORT).show());
            } catch (Exception e) {
                String msg = e.getMessage() == null ? "未知错误" : e.getMessage();
                MAIN.post(() -> Toast.makeText(appCtx, "保存失败：" + msg, Toast.LENGTH_LONG).show());
            }
        });
    }

    private String extractTitle(Intent intent) {
        if (intent == null) return "";
        CharSequence subj = intent.getCharSequenceExtra(Intent.EXTRA_SUBJECT);
        return subj == null ? "" : subj.toString().trim();
    }

    private String extractUrl(Intent intent) {
        if (intent == null) return null;
        StringBuilder buf = new StringBuilder();
        CharSequence text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT);
        if (text != null) buf.append(text).append('\n');
        CharSequence proc = intent.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT);
        if (proc != null) buf.append(proc).append('\n');
        ClipData clip = intent.getClipData();
        if (clip != null) {
            for (int i = 0; i < clip.getItemCount(); i++) {
                CharSequence c = clip.getItemAt(i).coerceToText(this);
                if (c != null) buf.append(c).append('\n');
            }
        }
        Matcher m = URL_RE.matcher(buf.toString());
        if (m.find()) {
            return m.group();
        }
        return null;
    }
}
