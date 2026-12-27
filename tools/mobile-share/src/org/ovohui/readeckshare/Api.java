// SPDX-License-Identifier: AGPL-3.0-only
package org.ovohui.readeckshare;

import android.content.Context;
import android.webkit.CookieManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/**
 * Readeck API calls for OAuth device login, bookmark upload, and Site Cookies sync.
 */
final class Api {
    static final String SCOPE = "bookmarks:read bookmarks:write profile:read";

    static final class ApiException extends Exception {
        final int status;
        final String body;

        ApiException(int status, String body) {
            super("HTTP " + status + (body == null || body.isEmpty() ? "" : " " + body));
            this.status = status;
            this.body = body == null ? "" : body;
        }

        String reason() {
            try {
                JSONObject o = new JSONObject(body);
                if (o.has("error_description")) return o.getString("error_description");
                if (o.has("error")) return o.getString("error");
                if (o.has("message")) return o.getString("message");
                if (o.has("errors")) return o.get("errors").toString();
            } catch (Exception ignored) {
            }
            return body.isEmpty() ? "HTTP " + status : body;
        }
    }

    private Api() {
    }

    static String normalize(String base) {
        String b = base == null ? "" : base.trim();
        while (b.endsWith("/")) {
            b = b.substring(0, b.length() - 1);
        }
        return b;
    }

    private static String callRaw(String method, String url, byte[] rawPayload, String contentType,
                                  String token, int readTimeoutMs) throws IOException, ApiException {
        HttpURLConnection conn = (HttpURLConnection) new URL(url).openConnection();
        try {
            conn.setRequestMethod(method);
            conn.setConnectTimeout(15000);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestProperty("Accept", "application/json");
            conn.setRequestProperty("User-Agent", "ReadeckApp/" + Prefs.APP_VERSION + " (Android)");
            if (token != null && !token.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + token);
            }
            if (rawPayload != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", contentType);
                conn.setFixedLengthStreamingMode(rawPayload.length);
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(rawPayload);
                }
            }

            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            String body = readAll(in);
            if (code >= 400) {
                throw new ApiException(code, body);
            }
            return body;
        } finally {
            conn.disconnect();
        }
    }

    private static JSONObject call(String method, String url, JSONObject payload, String token,
                                   int readTimeoutMs) throws IOException, ApiException {
        byte[] raw = payload == null ? null : payload.toString().getBytes(StandardCharsets.UTF_8);
        String body = callRaw(method, url, raw, "application/json", token, readTimeoutMs);
        if (body.isEmpty()) {
            return new JSONObject();
        }
        try {
            return new JSONObject(body);
        } catch (Exception e) {
            throw new IOException("服务器返回了非 JSON 内容：" + body.substring(0, Math.min(200, body.length())));
        }
    }

    private static String readAll(InputStream in) throws IOException {
        if (in == null) return "";
        try (InputStream src = in) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = src.read(buf)) > 0) {
                out.write(buf, 0, n);
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        }
    }

    static String registerClient(String base) throws IOException, ApiException {
        JSONObject body = new JSONObject();
        try {
            body.put("client_name", "Readeck Android " + Prefs.APP_VERSION);
            body.put("client_uri", "https://github.com/ovohui/readeck");
            body.put("software_id", "org.ovohui.readeckshare");
            body.put("software_version", Prefs.APP_VERSION);
            body.put("redirect_uris", new JSONArray().put("readeckshare://oauth-callback"));
            body.put("grant_types", new JSONArray().put("urn:ietf:params:oauth:grant-type:device_code"));
            body.put("token_endpoint_auth_method", "none");
            body.put("response_types", new JSONArray().put("code"));
        } catch (Exception e) {
            throw new IOException(e);
        }
        JSONObject rsp = call("POST", base + "/api/oauth/client", body, null, 20000);
        try {
            return rsp.getString("client_id");
        } catch (Exception e) {
            throw new IOException("服务器没有返回 client_id：" + rsp);
        }
    }

    static JSONObject startDevice(String base, String clientId) throws IOException, ApiException {
        JSONObject body = new JSONObject();
        try {
            body.put("client_id", clientId);
            body.put("scope", SCOPE);
        } catch (Exception e) {
            throw new IOException(e);
        }
        return call("POST", base + "/api/oauth/device", body, null, 20000);
    }

    static String pollDevice(String base, String clientId, String deviceCode)
            throws IOException, ApiException {
        JSONObject body = new JSONObject();
        try {
            body.put("grant_type", "urn:ietf:params:oauth:grant-type:device_code");
            body.put("device_code", deviceCode);
            body.put("client_id", clientId);
        } catch (Exception e) {
            throw new IOException(e);
        }
        try {
            JSONObject rsp = call("POST", base + "/api/oauth/token", body, null, 20000);
            return rsp.optString("access_token", "");
        } catch (ApiException e) {
            if (e.status == 400 && e.body.contains("authorization_pending")) {
                return null;
            }
            throw e;
        }
    }

    static JSONObject profile(String base, String token) throws IOException, ApiException {
        return call("GET", base + "/api/profile", null, token, 20000);
    }

    /**
     * Fetches Site Cookies from the Readeck server (admin token) and injects them
     * into Android's CookieManager so WebView captures carry authenticated sessions
     * for Xiaohongshu, Zhihu, Bilibili, Tieba, Douyin, Xiaoheihe, etc.
     */
    static int syncSiteCookies(Context ctx, String base, String token) throws IOException, ApiException {
        if (token == null || token.isEmpty()) {
            return 0;
        }
        String raw = callRaw("GET", base + "/api/sitecookies", null, null, token, 20000);
        if (raw == null || raw.isEmpty()) {
            return 0;
        }
        JSONArray arr;
        try {
            arr = new JSONArray(raw);
        } catch (Exception e) {
            return 0;
        }

        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        int syncedDomains = 0;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            String domain = item.optString("domain", "").trim();
            String cookies = item.optString("cookies", "").trim();
            if (domain.isEmpty() || cookies.isEmpty()) continue;
            String cleanDomain = domain.startsWith(".") ? domain.substring(1) : domain;
            String cookieUrl = "https://" + cleanDomain + "/";
            String[] pairs = cookies.split(";");
            for (String pair : pairs) {
                String p = pair.trim();
                if (!p.isEmpty() && p.contains("=")) {
                    cm.setCookie(cookieUrl, p + "; Domain=." + cleanDomain + "; Path=/");
                }
            }
            syncedDomains++;
        }
        cm.flush();
        Prefs.setLastCookieSyncMs(ctx, System.currentTimeMillis());
        return syncedDomains;
    }

    /**
     * Uploads a bookmark using multipart/form-data when HTML is present to avoid
     * JSON string-escaping overhead on large pages.
     */
    static void createBookmark(String base, String token, String url, String title, String html)
            throws IOException, ApiException {
        if (html == null || html.isEmpty()) {
            JSONObject body = new JSONObject();
            try {
                body.put("url", url);
                if (title != null && !title.isEmpty()) {
                    body.put("title", title);
                }
            } catch (Exception e) {
                throw new IOException(e);
            }
            call("POST", base + "/api/bookmarks", body, token, 120000);
            return;
        }

        String boundary = "----ReadeckBoundary" + System.currentTimeMillis();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        writeFormField(out, boundary, "url", url);
        if (title != null && !title.isEmpty()) {
            writeFormField(out, boundary, "title", title);
        }
        out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write("Content-Disposition: form-data; name=\"html\"; filename=\"index.html\"\r\n".getBytes(StandardCharsets.UTF_8));
        out.write("Content-Type: text/html; charset=utf-8\r\n\r\n".getBytes(StandardCharsets.UTF_8));
        out.write(html.getBytes(StandardCharsets.UTF_8));
        out.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));

        callRaw("POST", base + "/api/bookmarks", out.toByteArray(),
                "multipart/form-data; boundary=" + boundary, token, 120000);
    }

    private static void writeFormField(ByteArrayOutputStream out, String boundary, String name, String value)
            throws IOException {
        out.write(("--" + boundary + "\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(("Content-Disposition: form-data; name=\"" + name + "\"\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        out.write(value.getBytes(StandardCharsets.UTF_8));
        out.write("\r\n".getBytes(StandardCharsets.UTF_8));
    }
}
