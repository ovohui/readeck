// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package routes_test

import (
	"encoding/json"
	"net/http"
	"net/url"
	"strings"
	"testing"

	"github.com/stretchr/testify/require"

	"codeberg.org/readeck/readeck/internal/bookmarks"
	"codeberg.org/readeck/readeck/internal/sitecookies"
	. "codeberg.org/readeck/readeck/internal/testing" //revive:disable:dot-imports
)

func TestCustomFeaturesAndUIEndToEnd(t *testing.T) {
	app := NewTestApp(t)
	defer app.Close(t)

	// Switch admin user interface language to Simplified Chinese (zh-CN)
	admin := app.Users["admin"]
	require.NotNil(t, admin)
	admin.User.Settings.Lang = "zh-CN"
	require.NoError(t, admin.User.Save())

	sitecookies.SetFileName(t.TempDir() + "/site-cookies.json")

	webClient := app.Client(WithSession("admin"))
	apiClient := app.Client(WithToken("admin"))

	// 1. Verify unified /cookies settings UI, full side menu, and zh-CN localization
	var createdUID string
	apiClient.Sequence(
		t,
		RT(
			WithMethod(http.MethodPost),
			WithTarget("/api/sitecookies"),
			WithBody(map[string]any{
				"domain":  "xiaohongshu.com",
				"name":    "主力号",
				"cookies": "web_session=04006987654321secret; a1=198abcdef123456",
				"headers": map[string]string{"Referer": "https://www.xiaohongshu.com/"},
			}),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusCreated)
				var sc sitecookies.SiteCookie
				require.NoError(t, json.Unmarshal(r.Body, &sc))
				require.NotEmpty(t, sc.UID)
				createdUID = sc.UID
			}),
		),
	)

	// Seed a CookieCloud entry to verify duplicate label suppression.
	require.NoError(t, sitecookies.SaveCookie(&sitecookies.SiteCookie{
		Domain:  "bilibili.com",
		Name:    "cookiecloud",
		Cookies: "SESSDATA=abcdef1234567890",
		Source:  "cookiecloud",
	}))

	webClient.Sequence(
		t,
		RT(
			WithTarget("/cookies"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				body := string(r.Body)
				// Unified Chinese UI strings
				require.Contains(t, body, "站点 Cookie")
				require.Contains(t, body, "自定义 Referer（可选）")
				require.Contains(t, body, "手动添加")
				require.Contains(t, body, "按域名筛选…")
				require.Contains(t, body, "全部来源")
				// CookieCloud default name must not duplicate the badge text
				require.NotContains(t, body, "· cookiecloud")
				// Unified settings sidebar links must all be present
				require.Contains(t, body, "/profile/password")
				require.Contains(t, body, "/profile/tokens")
				require.Contains(t, body, "/profile/export")
				require.Contains(t, body, "/admin/users")
				// Cookie secret must be masked in list view, while exposed only on edit button data attribute
				require.Contains(t, body, "web_session=0400••••; a1=198a••••")
				// Legacy unstyled classes must be gone
				require.NotContains(t, body, `class="card"`)
				require.NotContains(t, body, `class="input"`)
			}),
		),
	)

	// Regular user accounts must not be allowed to view or manage global site cookies.
	app.Client(WithSession("user")).Sequence(
		t,
		RT(
			WithName("GET_cookies_forbidden_for_user"),
			WithTarget("/cookies"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusForbidden)
			}),
		),
	)
	app.Client(WithToken("user")).Sequence(
		t,
		RT(
			WithName("GET_api_sitecookies_forbidden_for_user"),
			WithTarget("/api/sitecookies"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusForbidden)
			}),
		),
	)

	// Update and delete via API
	apiClient.Sequence(
		t,
		RT(
			WithMethod(http.MethodPut),
			WithTarget("/api/sitecookies/"+createdUID),
			WithBody(map[string]any{
				"domain":  "xiaohongshu.com",
				"name":    "更新备注",
				"cookies": "web_session=updated999999999",
			}),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
			}),
		),
		RT(
			WithMethod(http.MethodDelete),
			WithTarget("/api/sitecookies/"+createdUID),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusNoContent)
			}),
		),
	)

	// 2. Verify bookmark reader sidebar, SVG WYSIWYG editor UI, XSS sanitization,
	//    full-text/CJK word count sync, and Obsidian Markdown export.
	require.NotEmpty(t, admin.Bookmarks)
	var bmUID string
	for _, b := range admin.Bookmarks {
		if b.State == 0 && len(b.Files) > 0 {
			bmUID = b.UID
			break
		}
	}
	if bmUID == "" {
		bmUID = admin.Bookmarks[0].UID
	}

	webClient.Sequence(
		t,
		RT(
			WithTarget("/bookmarks/"+bmUID+"/content"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				body := string(r.Body)
				require.Contains(t, body, `data-contenteditor-hidden-class="hidden"`)
				require.Contains(t, body, "#o-bold")
				require.Contains(t, body, "#o-code")
				require.Contains(t, body, "form-textarea")
			}),
		),
		RT(
			WithMethod(http.MethodPost),
			WithTarget("/bookmarks/"+bmUID+"/content"),
			WithHeader("Origin", "https://readeck.example.org"),
			WithHeader("Content-Type", "application/x-www-form-urlencoded"),
			WithBody(url.Values{
				"content": []string{
					`<h2>深度改造测试章节</h2>` +
						`<p onclick="evil()">这是一段全新的中文归档正文，用于验证全文索引与字数同步。</p>` +
						`<script>window.hacked=1</script>` +
						`<a href="javascript:alert(1)">危险链接</a>`,
				},
			}.Encode()),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusSeeOther)
			}),
		),
		RT(
			WithName("GET_bookmarks_content_after_save"),
			WithTarget("/bookmarks/"+bmUID+"/content"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				require.Contains(t, string(r.Body), "深度改造测试章节")
			}),
		),
	)

	// Verify permission guard blocks disabled/unprivileged users from writing content
	app.Client(WithSession("disabled")).Sequence(
		t,
		RT(
			WithTarget("/bookmarks/"+bmUID+"/content"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusForbidden)
			}),
		),
	)

	apiClient.Sequence(
		t,
		RT(
			WithTarget("/api/bookmarks/"+bmUID+"/article"),
			WithHeader("Accept", "text/html"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				article := string(r.Body)
				require.Contains(t, article, "深度改造测试章节")
				require.Contains(t, article, "全新的中文归档正文")
				require.NotContains(t, strings.ToLower(article), "<script")
				require.NotContains(t, strings.ToLower(article), "onclick")
				require.NotContains(t, strings.ToLower(article), "javascript:")
			}),
		),
		RT(
			WithTarget("/api/bookmarks/"+bmUID),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				var info map[string]any
				require.NoError(t, json.Unmarshal(r.Body, &info))
				wc, _ := info["word_count"].(float64)
				require.GreaterOrEqual(t, int(wc), 30, "CJK word_count must reflect edited Chinese text")
				rt, _ := info["reading_time"].(float64)
				require.GreaterOrEqual(t, int(rt), 1, "reading_time must round up to at least 1 minute")
			}),
		),
		RT(
			WithTarget("/api/bookmarks/"+bmUID+"/article.md"),
			WithHeader("Accept", "text/markdown"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				md := string(r.Body)
				require.Contains(t, md, "## 深度改造测试章节")
				require.Contains(t, md, "全新的中文归档正文")
			}),
		),
	)

	// 3. Verify list-ai is NOT attached when AI is disabled for the user
	webClient.Sequence(
		t,
		RT(
			WithName("GET_unread_no_list_ai_when_disabled"),
			WithTarget("/bookmarks/unread"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				body := string(r.Body)
				require.NotContains(t, body, `data-controller="bulk list-ai"`)
				require.Contains(t, body, `data-controller="bulk"`)
			}),
		),
		// 4. Verify /bookmarks/folders/manage renders Settings sidebar & preserves redirect target
		RT(
			WithName("GET_folders_manage"),
			WithTarget("/bookmarks/folders/manage"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				body := string(r.Body)
				require.Contains(t, body, "文件夹设置")
				require.Contains(t, body, "/profile/tokens")
				require.Contains(t, body, `name="_to" value="/bookmarks/folders/manage"`)
			}),
		),
		RT(
			WithName("POST_folders_create_redirect_manage"),
			WithMethod(http.MethodPost),
			WithTarget("/bookmarks/folders"),
			WithHeader("Origin", "https://readeck.example.org"),
			WithHeader("Content-Type", "application/x-www-form-urlencoded"),
			WithBody(url.Values{
				"name": []string{"技术阅读"},
				"_to":  []string{"/bookmarks/folders/manage"},
			}.Encode()),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusSeeOther)
				require.True(t, strings.HasSuffix(r.Header.Get("Location"), "/bookmarks/folders/manage"), "unexpected redirect Location: %s", r.Header.Get("Location"))
			}),
		),
	)

	// 5. Verify bookmarks inside a locked folder are hidden from /dashboard and /bookmarks/unread
	secretFolder, err := bookmarks.Folders.Create(admin.User.ID, nil, "私密隐藏")
	require.NoError(t, err)
	require.NoError(t, bookmarks.Folders.SetLock(admin.User.ID, secretFolder.ID, "secret123"))
	var targetBm *bookmarks.Bookmark
	for _, b := range admin.Bookmarks {
		if b.UID == bmUID {
			targetBm = b
			break
		}
	}
	require.NotNil(t, targetBm)
	require.NoError(t, targetBm.Update(map[string]any{"folder_id": secretFolder.ID}))

	webClient.Sequence(
		t,
		RT(
			WithName("GET_dashboard_hides_locked_folder_bookmark"),
			WithTarget("/dashboard"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				require.NotContains(t, string(r.Body), targetBm.UID)
			}),
		),
		RT(
			WithName("GET_unread_hides_locked_folder_bookmark"),
			WithTarget("/bookmarks/unread"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				require.NotContains(t, string(r.Body), targetBm.UID)
			}),
		),
	)
}
