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
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Readeck API calls for OAuth device login, native bookmark list/actions,
 * extension-style HTML capture uploads, and bidirectional Site Cookies sync.
 */
final class Api {
    static final String SCOPE = "bookmarks:read bookmarks:write profile:read";
    private static final Pattern URL_PATTERN = Pattern.compile("https?://[^\\s\\u3000\"'<>()（）【】]+");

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

    static String extractFirstUrl(String text) {
        if (text == null || text.isEmpty()) return "";
        Matcher m = URL_PATTERN.matcher(text);
        if (m.find()) {
            String u = m.group();
            while (u.endsWith(".") || u.endsWith(",") || u.endsWith(";") || u.endsWith("!") || u.endsWith("！")) {
                u = u.substring(0, u.length() - 1);
            }
            return u;
        }
        return "";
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

    static JSONArray listBookmarks(String base, String token, String filter, String search, int limit)
            throws IOException, ApiException {
        StringBuilder url = new StringBuilder(base).append("/api/bookmarks?limit=").append(limit);
        if (search != null && !search.trim().isEmpty()) {
            url.append("&search=").append(URLEncoder.encode(search.trim(), "UTF-8"));
        }
        if ("unread".equals(filter)) {
            url.append("&is_archived=false");
        } else if ("favorites".equals(filter)) {
            url.append("&is_marked=true");
        } else if ("archives".equals(filter)) {
            url.append("&is_archived=true");
        } else if ("article".equals(filter) || "video".equals(filter) || "photo".equals(filter)) {
            url.append("&type=").append(filter);
        }
        String raw = callRaw("GET", url.toString(), null, null, token, 20000);
        if (raw == null || raw.isEmpty()) return new JSONArray();
        try {
            return new JSONArray(raw);
        } catch (Exception e) {
            try {
                JSONObject obj = new JSONObject(raw);
                return obj.optJSONArray("items") != null ? obj.optJSONArray("items") : new JSONArray();
            } catch (Exception ignored) {
                return new JSONArray();
            }
        }
    }

    static JSONArray listBookmarksByFolder(String base, String token, int folderId, int limit)
            throws IOException, ApiException {
        String fParam = folderId <= 0 ? "root" : String.valueOf(folderId);
        String url = base + "/api/bookmarks?limit=" + limit + "&folder=" + fParam;
        String raw = callRaw("GET", url, null, null, token, 20000);
        if (raw == null || raw.isEmpty()) return new JSONArray();
        try {
            return new JSONArray(raw);
        } catch (Exception e) {
            try {
                JSONObject obj = new JSONObject(raw);
                return obj.optJSONArray("items") != null ? obj.optJSONArray("items") : new JSONArray();
            } catch (Exception ignored) {
                return new JSONArray();
            }
        }
    }

    static JSONArray listFolders(String base, String token) throws IOException, ApiException {
        String raw = callRaw("GET", base + "/api/bookmarks/folders", null, null, token, 20000);
        if (raw == null || raw.isEmpty()) return new JSONArray();
        try {
            return new JSONArray(raw);
        } catch (Exception e) {
            return new JSONArray();
        }
    }

    static void createFolder(String base, String token, String name, int parentId)
            throws IOException, ApiException {
        createFolderFull(base, token, name, parentId, "", "");
    }

    static void createFolderFull(String base, String token, String name, int parentId, String coverUrl, String password)
            throws IOException, ApiException {
        JSONObject body = new JSONObject();
        try {
            body.put("name", name);
            if (parentId > 0) body.put("parent_id", parentId);
            if (coverUrl != null && !coverUrl.trim().isEmpty()) body.put("cover_url", coverUrl.trim());
            if (password != null && !password.trim().isEmpty()) body.put("password", password.trim());
        } catch (Exception e) {
            throw new IOException(e);
        }
        callRaw("POST", base + "/api/bookmarks/folders",
                body.toString().getBytes(StandardCharsets.UTF_8),
                "application/json", token, 20000);
    }

    static void updateFolder(String base, String token, int id, String name, String coverUrl,
                             String lockAction, String password) throws IOException, ApiException {
        JSONObject body = new JSONObject();
        try {
            if (name != null) body.put("name", name);
            if (coverUrl != null) body.put("cover_url", coverUrl);
            if (lockAction != null && !lockAction.isEmpty()) body.put("lock_action", lockAction);
            if (password != null && !password.isEmpty()) {
                body.put("password", password);
                body.put("current_password", password);
            }
        } catch (Exception e) {
            throw new IOException(e);
        }
        callRaw("POST", base + "/api/bookmarks/folders/" + id + "/update",
                body.toString().getBytes(StandardCharsets.UTF_8),
                "application/json", token, 20000);
    }

    static void assignBookmarksToFolder(String base, String token, int folderId, java.util.List<String> bookmarkIds)
            throws IOException, ApiException {
        JSONObject body = new JSONObject();
        try {
            JSONArray arr = new JSONArray();
            for (String id : bookmarkIds) arr.put(id);
            body.put("bookmark_ids", arr);
        } catch (Exception e) {
            throw new IOException(e);
        }
        callRaw("POST", base + "/api/bookmarks/folders/" + Math.max(0, folderId) + "/bookmarks",
                body.toString().getBytes(StandardCharsets.UTF_8),
                "application/json", token, 20000);
    }

    static void renameFolder(String base, String token, int id, String name)
            throws IOException, ApiException {
        JSONObject body = new JSONObject();
        try { body.put("name", name); } catch (Exception e) { throw new IOException(e); }
        callRaw("POST", base + "/api/bookmarks/folders/" + id + "/rename",
                body.toString().getBytes(StandardCharsets.UTF_8),
                "application/json", token, 20000);
    }

    static void folderPasswordAction(String base, String token, int id, String action, String password)
            throws IOException, ApiException {
        JSONObject body = new JSONObject();
        try { body.put("password", password == null ? "" : password); } catch (Exception e) { throw new IOException(e); }
        callRaw("POST", base + "/api/bookmarks/folders/" + id + "/" + action,
                body.toString().getBytes(StandardCharsets.UTF_8),
                "application/json", token, 20000);
    }

    static void deleteFolder(String base, String token, int id) throws IOException, ApiException {
        callRaw("DELETE", base + "/api/bookmarks/folders/" + id, null, null, token, 20000);
    }

    static void refetchBookmark(String base, String token, String uid) throws IOException, ApiException {
        callRaw("POST", base + "/api/bookmarks/" + uid + "/refetch", new byte[0],
                "application/json", token, 20000);
    }

    static void updateBookmark(String base, String token, String uid, JSONObject patch)
            throws IOException, ApiException {
        callRaw("PATCH", base + "/api/bookmarks/" + uid,
                patch.toString().getBytes(StandardCharsets.UTF_8),
                "application/json", token, 20000);
    }

    static void deleteBookmark(String base, String token, String uid)
            throws IOException, ApiException {
        callRaw("DELETE", base + "/api/bookmarks/" + uid, null, null, token, 20000);
    }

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

    static void pushSiteCookie(String base, String token, String domain, String cookies)
            throws IOException, ApiException {
        JSONObject body = new JSONObject();
        try {
            body.put("domain", domain);
            body.put("cookies", cookies);
        } catch (Exception e) {
            throw new IOException(e);
        }
        callRaw("POST", base + "/api/sitecookies",
                body.toString().getBytes(StandardCharsets.UTF_8),
                "application/json", token, 20000);
    }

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
