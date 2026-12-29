// SPDX-License-Identifier: AGPL-3.0-only
package org.ovohui.readeckshare;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;

/** Settings shared by the unified Readeck app and its share receiver. */
final class Prefs {
    static final String DEFAULT_SERVER = "https://myreadeck.zh.ovohui.com:15351";
    static final String APP_VERSION = "V1.1.4";

    private Prefs() {
    }

    private static SharedPreferences sp(Context ctx) {
        return ctx.getSharedPreferences("readeck-share", Context.MODE_PRIVATE);
    }

    static String server(Context ctx) {
        String v = sp(ctx).getString("server", DEFAULT_SERVER);
        return Api.normalize(v == null || v.isEmpty() ? DEFAULT_SERVER : v);
    }

    static void setServer(Context ctx, String v) {
        sp(ctx).edit().putString("server", Api.normalize(v)).apply();
    }

    static String token(Context ctx) {
        String v = sp(ctx).getString("token", "");
        return v == null ? "" : v;
    }

    static void setToken(Context ctx, String v) {
        sp(ctx).edit().putString("token", v == null ? "" : v.trim()).apply();
    }

    /** "light", "dark", or "system" */
    static String themeMode(Context ctx) {
        String v = sp(ctx).getString("themeMode", "system");
        if (!"light".equals(v) && !"dark".equals(v) && !"system".equals(v)) {
            return "system";
        }
        return v;
    }

    static void setThemeMode(Context ctx, String mode) {
        sp(ctx).edit().putString("themeMode", mode).apply();
    }

    static boolean isDark(Context ctx) {
        String m = themeMode(ctx);
        if ("dark".equals(m)) return true;
        if ("light".equals(m)) return false;
        int mask = ctx.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK;
        return mask == Configuration.UI_MODE_NIGHT_YES;
    }

    /** "grid" (icons) or "detail" (list) */
    static String folderViewMode(Context ctx) {
        String v = sp(ctx).getString("folderViewMode", "grid");
        return "detail".equals(v) ? "detail" : "grid";
    }

    static void setFolderViewMode(Context ctx, String mode) {
        sp(ctx).edit().putString("folderViewMode", "detail".equals(mode) ? "detail" : "grid").apply();
    }

    static long lastCookieSyncMs(Context ctx) {
        return sp(ctx).getLong("lastCookieSyncMs", 0L);
    }

    static void setLastCookieSyncMs(Context ctx, long ms) {
        sp(ctx).edit().putLong("lastCookieSyncMs", ms).apply();
    }
}
