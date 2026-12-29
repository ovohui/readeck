// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package routes

import (
	"encoding/json"
	"net/http"
	"net/url"
	"strconv"
	"strings"
	"time"

	"codeberg.org/readeck/readeck/internal/server"
	"codeberg.org/readeck/readeck/internal/server/urls"
)

func (h *viewsRouter) bookmarkRotate(w http.ResponseWriter, r *http.Request) {
	b := getBookmark(r.Context())
	_ = r.ParseForm()
	target := strings.TrimSpace(r.FormValue("target"))
	if target == "" {
		target = "cover"
	}
	angle, err := strconv.Atoi(strings.TrimSpace(r.FormValue("angle")))
	if err != nil {
		angle = 90
	}

	// If target is a full or relative /bm/... URL, extract the resource path after /<fname>/
	if strings.Contains(target, "/bm/") {
		if u, uErr := url.Parse(target); uErr == nil {
			parts := strings.Split(strings.Trim(u.Path, "/"), "/")
			if len(parts) >= 5 && parts[0] == "bm" {
				target = strings.Join(parts[3:], "/")
			}
		}
	}

	rotErr := b.RotateResource(target, angle)
	if wantsJSON(r) {
		w.Header().Set("Content-Type", "application/json")
		if rotErr != nil {
			w.WriteHeader(http.StatusBadRequest)
			_ = json.NewEncoder(w).Encode(map[string]any{"ok": false, "error": rotErr.Error()})
			return
		}
		_ = json.NewEncoder(w).Encode(map[string]any{
			"ok":  true,
			"ts":  time.Now().UnixMilli(),
			"url": urls.AbsoluteURL(r, "/bookmarks", b.UID).String(),
		})
		return
	}

	if rotErr != nil {
		_ = server.AddFlash(w, r, "error", "旋转图片失败："+rotErr.Error())
	} else {
		_ = server.AddFlash(w, r, "success", "图片方向已旋转并保存。")
	}
	if target == "cover" {
		server.Redirect(w, r, "/bookmarks/"+b.UID+"/cover")
		return
	}
	server.Redirect(w, r, "/bookmarks/"+b.UID)
}
