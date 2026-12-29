// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package routes

import (
	"encoding/json"
	"fmt"
	"net/http"
	"time"

	"github.com/doug-martin/goqu/v9"

	"codeberg.org/readeck/readeck/internal/auth"
	"codeberg.org/readeck/readeck/internal/bookmarks"
	"codeberg.org/readeck/readeck/internal/bookmarks/tasks"
	"codeberg.org/readeck/readeck/internal/server"
	"codeberg.org/readeck/readeck/pkg/base58"
	"codeberg.org/readeck/readeck/internal/db/types"
)

func queueRefetch(b *bookmarks.Bookmark) error {
	if b.URL == "" {
		return fmt.Errorf("书签缺少原始 URL")
	}
	if err := b.Update(map[string]any{
		"state":   bookmarks.StateLoading,
		"errors":  types.Strings{},
		"updated": time.Now().UTC(),
	}); err != nil {
		_ = b.Update(map[string]any{
			"state":   bookmarks.StateLoading,
			"updated": time.Now().UTC(),
		})
	}
	return tasks.ExtractPageTask.Run(b.ID, tasks.ExtractParams{
		BookmarkID: b.ID,
		RequestID:  base58.NewUUID(),
		FindMain:   true,
	})
}

func (h *viewsRouter) bookmarkRefetch(w http.ResponseWriter, r *http.Request) {
	b := getBookmark(r.Context())
	err := queueRefetch(b)
	if wantsJSON(r) {
		w.Header().Set("Content-Type", "application/json")
		if err != nil {
			w.WriteHeader(http.StatusBadRequest)
			_ = json.NewEncoder(w).Encode(map[string]any{"ok": false, "error": err.Error()})
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]any{"ok": true})
		return
	}
	if err != nil {
		_ = server.AddFlash(w, r, "error", "重新抓取失败："+err.Error())
	} else {
		_ = server.AddFlash(w, r, "success", "已加入重新抓取队列，请稍后刷新查看新内容与封面。")
	}
	server.Redirect(w, r, "/bookmarks/"+b.UID)
}

func (api *apiRouter) bookmarkRefetch(w http.ResponseWriter, r *http.Request) {
	b := getBookmark(r.Context())
	if err := queueRefetch(b); err != nil {
		server.Err(w, r, err)
		return
	}
	server.Render(w, r, http.StatusAccepted, map[string]any{"ok": true, "id": b.UID})
}

func (h *viewsRouter) refetchMissingCovers(w http.ResponseWriter, r *http.Request) {
	u := auth.GetUser(r.Context())
	rows := []*bookmarks.Bookmark{}
	err := bookmarks.Bookmarks.Query().
		Where(goqu.C("user_id").Eq(u.ID), goqu.C("state").Eq(bookmarks.StateLoaded)).
		Order(goqu.C("created").Desc()).
		Limit(200).
		ScanStructs(&rows)
	if err != nil {
		_ = server.AddFlash(w, r, "error", "扫描缺失封面书签失败："+err.Error())
		server.Redirect(w, r, "/bookmarks/storage")
		return
	}

	queued := 0
	for _, b := range rows {
		if queued >= 30 {
			break
		}
		if f, ok := b.Files["image"]; ok && f != nil && f.Name != "" {
			continue
		}
		if err := queueRefetch(b); err == nil {
			queued++
		}
	}
	if queued == 0 {
		_ = server.AddFlash(w, r, "success", "所有近期书签均已有封面，无需补抓。")
	} else {
		_ = server.AddFlash(w, r, "success", fmt.Sprintf("已将 %d 个缺失封面的书签加入重新抓取队列。", queued))
	}
	server.Redirect(w, r, "/bookmarks/storage")
}
