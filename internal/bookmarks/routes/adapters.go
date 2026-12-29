// SPDX-FileCopyrightText: © 2026 Readeck custom build
//
// SPDX-License-Identifier: AGPL-3.0-only

package routes

import (
	"io"
	"net/http"
	"strings"

	"codeberg.org/readeck/readeck/internal/bookmarks"
	"codeberg.org/readeck/readeck/internal/server"
	"codeberg.org/readeck/readeck/internal/server/urls"
)

func (h *viewsRouter) adapterList(w http.ResponseWriter, r *http.Request) {
	items, err := bookmarks.ListAdapters()
	if err != nil {
		server.Err(w, r, err)
		return
	}
	editName := strings.TrimSpace(r.URL.Query().Get("edit"))
	editCode := bookmarks.AdapterTemplateJS
	editEnabled := true
	if editName != "" {
		if src, en, err := bookmarks.ReadAdapter(editName); err == nil {
			editCode = src
			editEnabled = en
		}
	}
	server.RenderComponent(w, r, http.StatusOK, Views{}.adapterList(items, editName, editCode, editEnabled))
}

func (h *viewsRouter) adapterSave(w http.ResponseWriter, r *http.Request) {
	_ = r.ParseMultipartForm(4 << 20)
	name := strings.TrimSpace(r.FormValue("name"))
	code := r.FormValue("code")
	enabled := r.FormValue("enabled") != "0"

	if file, hdr, err := r.FormFile("file"); err == nil {
		defer file.Close() //nolint:errcheck
		if raw, err := io.ReadAll(io.LimitReader(file, 2<<20)); err == nil && len(raw) > 0 {
			code = string(raw)
			if name == "" && hdr != nil {
				name = hdr.Filename
			}
		}
	}

	if err := bookmarks.SaveAdapter(name, code, enabled); err != nil {
		_ = server.AddFlash(w, r, "error", "保存适配器失败："+err.Error())
	} else {
		_ = server.AddFlash(w, r, "success", "适配器已保存并完成热重载。")
	}
	http.Redirect(w, r, urls.AbsoluteURL(r, "/bookmarks/adapters").String(), http.StatusSeeOther)
}

func (h *viewsRouter) adapterToggle(w http.ResponseWriter, r *http.Request) {
	_ = r.ParseForm()
	if err := bookmarks.ToggleAdapter(r.FormValue("name")); err != nil {
		_ = server.AddFlash(w, r, "error", "切换状态失败："+err.Error())
	} else {
		_ = server.AddFlash(w, r, "success", "适配器状态已切换并热重载。")
	}
	http.Redirect(w, r, urls.AbsoluteURL(r, "/bookmarks/adapters").String(), http.StatusSeeOther)
}

func (h *viewsRouter) adapterDelete(w http.ResponseWriter, r *http.Request) {
	_ = r.ParseForm()
	if err := bookmarks.DeleteAdapter(r.FormValue("name")); err != nil {
		_ = server.AddFlash(w, r, "error", "删除适配器失败："+err.Error())
	} else {
		_ = server.AddFlash(w, r, "success", "适配器已删除并热重载。")
	}
	http.Redirect(w, r, urls.AbsoluteURL(r, "/bookmarks/adapters").String(), http.StatusSeeOther)
}

func (h *viewsRouter) adapterReload(w http.ResponseWriter, r *http.Request) {
	bookmarks.ResetContentScriptCache()
	_ = server.AddFlash(w, r, "success", "已清空缓存并热重载全部网站适配器。")
	http.Redirect(w, r, urls.AbsoluteURL(r, "/bookmarks/adapters").String(), http.StatusSeeOther)
}

func (h *viewsRouter) adapterTemplate(w http.ResponseWriter, r *http.Request) {
	kind := r.URL.Query().Get("kind")
	if kind == "guide" {
		w.Header().Set("Content-Type", "text/markdown; charset=utf-8")
		w.Header().Set("Content-Disposition", `attachment; filename="readeck-adapter-ai-guide.md"`)
		_, _ = w.Write([]byte(bookmarks.AdapterAIGuideMD))
		return
	}
	w.Header().Set("Content-Type", "application/javascript; charset=utf-8")
	w.Header().Set("Content-Disposition", `attachment; filename="site-adapter-template.js"`)
	_, _ = w.Write([]byte(bookmarks.AdapterTemplateJS))
}
