// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package routes

import (
	"fmt"
	"net/http"
	"strings"

	"codeberg.org/readeck/readeck/internal/bookmarks"
	"codeberg.org/readeck/readeck/internal/server"
	"codeberg.org/readeck/readeck/internal/server/urls"
)

func (h *viewsRouter) domainSettingsView(w http.ResponseWriter, r *http.Request) {
	current := urls.PublicBaseURL()
	reqHost := r.Host
	if reqHost == "" {
		reqHost = r.URL.Host
	}
	server.RenderComponent(w, r, http.StatusOK, Views{}.domainSettings(current, reqHost))
}

func (h *viewsRouter) domainSettingsSave(w http.ResponseWriter, r *http.Request) {
	_ = r.ParseForm()
	raw := strings.TrimSpace(r.FormValue("public_base_url"))
	norm, err := urls.SetPublicBaseURL(raw)
	if err != nil {
		_ = server.AddFlash(w, r, "error", "域名格式无效，请输入类似 https://myreadeck.example.com:15351 的地址。")
		server.Redirect(w, r, "/bookmarks/settings/domain")
		return
	}

	target := norm
	if target == "" {
		scheme := "http"
		if r.TLS != nil || strings.EqualFold(r.Header.Get("X-Forwarded-Proto"), "https") {
			scheme = "https"
		}
		target = scheme + "://" + r.Host
	}
	updatedShares := bookmarks.Shares.RewriteBaseURL(target)

	if norm == "" {
		_ = server.AddFlash(w, r, "success", fmt.Sprintf("已恢复自动跟随访问域名，并同步更新 %d 条分享链接。", updatedShares))
	} else {
		_ = server.AddFlash(w, r, "success", fmt.Sprintf("已统一更新直链域名为 %s，并同步更新 %d 条历史分享链接。", norm, updatedShares))
	}
	server.Redirect(w, r, "/bookmarks/settings/domain")
}
