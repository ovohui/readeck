// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package routes_test

import (
	"encoding/json"
	"fmt"
	"net/http"
	"testing"

	"github.com/stretchr/testify/require"

	. "codeberg.org/readeck/readeck/internal/testing" //revive:disable:dot-imports
)

func TestFolderExplorerAPIAndNavigationPlacement(t *testing.T) {
	app := NewTestApp(t)
	defer app.Close(t)

	admin := app.Users["admin"]
	require.NotNil(t, admin)
	admin.User.Settings.Lang = "zh-CN"
	require.NoError(t, admin.User.Save())

	require.NotEmpty(t, admin.Bookmarks)
	bmUID := admin.Bookmarks[0].UID

	webClient := app.Client(WithSession("admin"))
	apiClient := app.Client(WithToken("admin"))

	// 1. Verify GET /api/bookmarks/folders returns 200 (not 405 Method Not Allowed)
	var folderID int
	apiClient.Sequence(
		t,
		RT(
			WithMethod(http.MethodGet),
			WithTarget("/api/bookmarks/folders"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
			}),
		),
		// 2. Create folder with custom cover
		RT(
			WithMethod(http.MethodPost),
			WithTarget("/api/bookmarks/folders"),
			WithBody(map[string]any{
				"name":      "精选摄影",
				"cover_url": "https://example.com/cover1.jpg",
			}),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusCreated)
				var rsp struct {
					ID int `json:"id"`
				}
				require.NoError(t, json.Unmarshal(r.Body, &rsp))
				require.Greater(t, rsp.ID, 0)
				folderID = rsp.ID
			}),
		),
	)

	// 3. Assign bookmark into folder, verify root vs folder filter, then update cover + name + lock
	apiClient.Sequence(
		t,
		RT(
			WithMethod(http.MethodPost),
			WithTarget(fmt.Sprintf("/api/bookmarks/folders/%d/bookmarks", folderID)),
			WithBody(map[string]any{"bookmark_ids": []string{bmUID}}),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
			}),
		),
		RT(
			WithMethod(http.MethodGet),
			WithTarget(fmt.Sprintf("/api/bookmarks?folder=%d", folderID)),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				require.Contains(t, string(r.Body), bmUID)
			}),
		),
		RT(
			WithMethod(http.MethodGet),
			WithTarget("/api/bookmarks?folder=root"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				require.NotContains(t, string(r.Body), bmUID)
			}),
		),
		// Edit folder: rename, change cover, and enable password lock
		RT(
			WithMethod(http.MethodPost),
			WithTarget(fmt.Sprintf("/api/bookmarks/folders/%d/update", folderID)),
			WithBody(map[string]any{
				"name":        "私密摄影集",
				"cover_url":   "https://example.com/cover2.jpg",
				"lock_action": "lock",
				"password":    "secret888",
			}),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
			}),
		),
		// While locked, bookmark is hidden everywhere and cover_url is not leaked
		RT(
			WithMethod(http.MethodGet),
			WithTarget(fmt.Sprintf("/api/bookmarks?folder=%d", folderID)),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				require.NotContains(t, string(r.Body), bmUID)
			}),
		),
		RT(
			WithMethod(http.MethodGet),
			WithTarget("/api/bookmarks/folders"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				body := string(r.Body)
				require.Contains(t, body, "私密摄影集")
				require.NotContains(t, body, "cover2.jpg")
			}),
		),
		// Unlock via API Bearer token -> bookmark and custom cover become accessible
		RT(
			WithMethod(http.MethodPost),
			WithTarget(fmt.Sprintf("/api/bookmarks/folders/%d/unlock", folderID)),
			WithBody(map[string]any{"password": "secret888"}),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
			}),
		),
		RT(
			WithMethod(http.MethodGet),
			WithTarget(fmt.Sprintf("/api/bookmarks?folder=%d", folderID)),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				require.Contains(t, string(r.Body), bmUID)
			}),
		),
		RT(
			WithMethod(http.MethodGet),
			WithTarget("/api/bookmarks/folders"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				require.Contains(t, string(r.Body), "cover2.jpg")
			}),
		),
	)

	// 4. Verify navigation placement & refetch o-sync icon on web views
	webClient.Sequence(
		t,
		RT(
			WithMethod(http.MethodGet),
			WithTarget("/bookmarks"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				html := string(r.Body)
				require.NotContains(t, html, "/bookmarks/adapters")
				require.NotContains(t, html, "/bookmarks/settings/domain")
				require.NotContains(t, html, "/bookmarks/storage")
			}),
		),
		RT(
			WithMethod(http.MethodGet),
			WithTarget("/profile"),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				html := string(r.Body)
				require.Contains(t, html, "/bookmarks/shares")
				require.Contains(t, html, "/bookmarks/adapters")
				require.Contains(t, html, "/bookmarks/storage")
				require.Contains(t, html, "/bookmarks/settings/domain")
			}),
		),
		RT(
			WithMethod(http.MethodGet),
			WithTarget("/bookmarks/" + bmUID),
			WithAssert(func(t *testing.T, r *Response) {
				r.AssertStatus(t, http.StatusOK)
				html := string(r.Body)
				require.Contains(t, html, "#o-sync")
				require.NotContains(t, html, "#o-refresh")
			}),
		),
	)
}
